import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { copyFileSync, mkdtempSync, rmSync, openSync, closeSync, readFileSync } from 'node:fs'
import { createServer, request } from 'node:http'
import { tmpdir, totalmem, release } from 'node:os'
import { resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { once } from 'node:events'

const root = resolve(import.meta.dirname, '../..')
const host = '127.0.0.1'
const url = port => 'http://' + host + ':' + port

export async function until(check, timeout = 90000) {
  const end = Date.now() + timeout
  do {
    if (await check()) return
    await delay(500)
  } while (Date.now() < end)
  throw new Error('等待超时 ' + check.toString().slice(0, 90))
}

function modelProxy(real) {
  const calls = { embed: 0, chat: 0 }
  const control = { fault: null, requests: [] }
  const gate = Promise.withResolvers()
  const server = createServer(async (req, res) => {
    const route = req.url
    if (!['/api/tags', '/api/chat', '/api/embed'].includes(route)) return res.writeHead(404).end()
    if (route !== '/api/tags') calls[route.slice(5)]++
    if (real) {
      const upstream = request((control.base ?? 'http://127.0.0.1:11434') + route, {
        method: req.method, headers: { 'content-type': 'application/json' }
      }, reply => {
        res.writeHead(reply.statusCode, reply.headers)
        if (route==='/api/chat' && control.readUsage) {
          let tail=''
          reply.setEncoding('utf8')
          reply.on('data',part=>{
            const frames=(tail+part).split('\n')
            tail=frames.pop()
            for (const line of frames) if (line.trim()) control.readUsage(JSON.parse(line))
          })
          reply.on('end',()=>{ if(tail.trim()) control.readUsage(JSON.parse(tail)) })
        }
        reply.on('error', () => res.destroy()).pipe(res)
      })
      upstream.on('error', () => res.destroy())
      res.on('close', () => upstream.destroy())
      req.pipe(upstream)
      return
    }
    try {
      let body = ''
      for await (const chunk of req) body += chunk
      res.setHeader('Content-Type', 'application/json')
      if (route === '/api/tags') return res.end(JSON.stringify({ models: [{ name: 'bge-m3:latest', model: 'bge-m3:latest' }] }))
      if (route === '/api/chat') control.requests.push(JSON.parse(body).messages)
      if (control.fault === route + ':504') return res.writeHead(504).end('{}')
      if (route === '/api/embed') {
        const { model, input } = JSON.parse(body)
        if (control.failBatch?.(input)) return res.writeHead(504).end('{}')
        return res.end(JSON.stringify({ model, embeddings: input.map(text => control.vector?.(text) ?? [1, ...Array(1023).fill(0)]) }))
      }
      res.setHeader('Content-Type', 'application/x-ndjson')
      const frame = (content, done) => JSON.stringify({ message: { role: 'assistant', content }, done, ...(done && control.usage) }) + '\n'
      if (control.fault==='late') await delay(1800)
      res.write(frame(control.first ?? '需要发票', false))
      if (control.fault === 'disconnect') {
        while (!res.destroyed) { await delay(80); res.write(frame('等待',false)) }
        return
      }
      if (control.fault === 'truncate') return res.end()
      if (control.fault === 'pause') {
        // Keep the model stream open until the backend disconnects or teardown runs.
        res.on('close', () => { control.disconnected = !res.writableEnded })
        await gate.promise
      } else if (!control.fault) await gate.promise
      res.end(frame(control.last ?? '和审批单 [1]。', true))
    } catch { res.destroy() }
  })
  return { server, calls, control, resume: gate.resolve }
}

export async function isolated(mode, test, { cache = true, suite = "rel01", upgrade = false, seedV10, retrieval, fallbackPort, orderDemo, aftercare, handoff, agentPort } = {}) {
  assert.ok(['fixed', 'real'].includes(mode))
  assert.ok(process.env.JAVA_HOME, '请设置 JAVA_HOME 指向 JDK 21')
  assert.match(suite,/^(rel0[1-5]|acl0[1-3]|ret0[1-7]|mod01|ord01|aft01|hof01|obs01)$/)
  const run = suite + randomBytes(6).toString('hex')
  const password = randomBytes(16).toString('hex')
  const dir = mkdtempSync(resolve(tmpdir(), run))
  const proxy = modelProxy(mode === 'real')
  const children = []
  const compose = (...args) => execFileSync('docker', ['compose', '-p', run, '-f',
    resolve(import.meta.dirname, 'compose.yaml'), ...args], {
    encoding: 'utf8', timeout: 90000, stdio: ['ignore','pipe','pipe'],
    env: { PATH: process.env.PATH, HOME: process.env.HOME, VERIFY_PASSWORD: password,
      COMPOSE_DISABLE_ENV_FILE: '1' }
  }).trim()
  const sql = query => compose('exec','-T','db','psql','-U','verify','-Atc',query)
  const env = { ...(suite === 'rel05' && { DIAGNOSTICS_MAX_FILE:'1KB' }), PATH: process.env.PATH, HOME: dir, JWT_SECRET: randomBytes(48).toString('base64'),
    JWT_ISSUER: run, SERVER_ADDRESS: host }
  async function start(name, jar, settings) {
    const log = resolve(dir, name + '.log')
    const archive = resolve(dir,name + '.jar')
    copyFileSync(resolve(root,jar),archive)
    const fd = openSync(log, 'w', 0o600)
    const child = spawn(resolve(process.env.JAVA_HOME, 'bin/java'), ['-jar', archive], {
      cwd: dir, env: { ...env, ...settings }, stdio: ['ignore',fd,fd]
    })
    closeSync(fd)
    children.push(child)
    let port
    await until(() => {
      const lines = readFileSync(log,'utf8')
      if (child.exitCode !== null) throw new Error(name + ' 启动失败 ' + (lines.match(/Caused by: [\w.$]+/g) || []))
      port = lines.match(/(?:Tomcat|Netty) started on port (\d+)/)?.[1]
      return port
    })
    return url(port)
  }
  async function stop(child) {
    if (child.exitCode !== null || child.signalCode) return
    const stopped = once(child,'exit')
    child.kill()
    const force = setTimeout(() => child.kill('SIGKILL'), 10000)
    await stopped
    clearTimeout(force)
  }
  console.log({ run, mode, commit: execFileSync('git',['rev-parse','HEAD'],{cwd:root,encoding:'utf8'}).trim(),
    system: release(), memory: totalmem(), node: process.version })
  try {
    compose('up','-d')
    const port = (service, internal) => {
      const address = compose('port',service,String(internal))
      assert.match(address, /^127\.0\.0\.1:\d+$/)
      return address.split(':')[1]
    }
    const db = port('db',5432), mq = port('mq',5672)
    const containers = compose('ps','--format','json').split('\n').map(line => JSON.parse(line))
    assert.equal(containers.length,2)
    assert.ok(containers.every(c => c.Project === run))
    console.log(containers.map(c => c.Image))
    await until(() => {
      try {
        if (sql('select current_database()') !== 'verify') return false
        compose('exec','-T','mq','rabbitmq-diagnostics','-q','check_port_connectivity')
        return true
      }
      catch { return false }
    })
    proxy.server.listen(0,host)
    await once(proxy.server,'listening')
    const jar = upgrade ? process.env.REL05_V10_JAR : 'target/enterprise-support-chat-0.1.0.jar'
    const settings = {
      PORT:'0', RAG_CACHE_ENABLED:String(cache), DATABASE_URL:'jdbc:postgresql://' + host + ':' + db + '/verify',
      DATABASE_USERNAME:'verify', DATABASE_PASSWORD:password, RABBITMQ_HOST:host, RABBITMQ_PORT:mq,
      RABBITMQ_USERNAME:'verify', RABBITMQ_PASSWORD:password, APP_ADMIN_USERNAME:'verifyadmin',
      APP_ADMIN_PASSWORD:password, APP_KNOWLEDGE_STORAGE_LOCALROOT:resolve(dir,'objects'),
      OLLAMA_BASE_URL:url(proxy.server.address().port)
    }
    if (retrieval) {
      assert.ok(['vector','hybrid','ranked'].includes(retrieval))
      Object.assign(settings,{SPRING_PROFILES_ACTIVE:'synthetic-evaluation',RAG_RETRIEVAL_MODE:retrieval,
        RAG_CITATION_FILTER_ENABLED:String(retrieval!=='vector')})
    }
    if(agentPort!==undefined){
      assert.ok(suite==='hof01' && mode==='fixed' && orderDemo && aftercare && Number.isInteger(agentPort))
      Object.assign(settings,{AGENT_ENABLED:'true',AGENT_OLLAMA_URL:url(agentPort)})
    }
    if(handoff){
      assert.ok(suite==='hof01' && mode==='fixed' && retrieval && Number.isInteger(handoff.port))
      Object.assign(settings,{HOF_URL:url(handoff.port),HOF_READ_TOKEN:handoff.read,
        HOF_WRITE_TOKEN:handoff.write,HOF_WRITE:'true',HOF_CLEANUP_INITIAL:'PT3S',HOF_CLEANUP_INTERVAL:'PT2S'})
    }
    if(aftercare){
      assert.ok(['aft01','hof01'].includes(suite) && mode==='fixed' && retrieval && Number.isInteger(aftercare.port))
      Object.assign(settings,{AFT_URL:url(aftercare.port),AFT_READ_TOKEN:aftercare.read,
        AFT_WRITE_TOKEN:aftercare.write,AFT_WRITE:'true'})
    }
    if(orderDemo){
      assert.ok(['ord01','hof01'].includes(suite) && mode==='fixed' && retrieval && Number.isInteger(orderDemo.port))
      Object.assign(settings,{ORDER_DEMO_ENABLED:'true',ORDER_DEMO_URL:url(orderDemo.port),ORDER_DEMO_TOKEN:orderDemo.token})
    }
    if(fallbackPort) {
      assert.ok(['mod01','obs01'].includes(suite) && mode==='fixed' && retrieval && Number.isInteger(fallbackPort))
      Object.assign(settings,{RAG_FALLBACK_ENABLED:'true',RAG_FALLBACK_URL:url(fallbackPort),
        RAG_FALLBACK_MODEL:'local-backup',RAG_GENERATION_TIMEOUT:'4s',RAG_PRIMARY_FIRST_TIMEOUT:'1s'})
    }
    const gatewayJar='gateway/target/support-api-gateway-0.1.0.jar'
    if (suite==='obs01') {
      settings.RAG_OBSERVATIONS_ENABLED='true'
      if (mode==='fixed') {
        await start('schema13',jar,{...settings,SPRING_FLYWAY_TARGET:'13',RAG_OBSERVATIONS_ENABLED:'false'})
        assert.equal(sql('select count(*) from flyway_schema_history where success'),'13')
        await stop(children.at(-1))
        compose('exec','-T','db','pg_dump','-U','verify','-Fc','-f','/tmp/v13.dump','verify')
        compose('exec','-T','db','createdb','-U','verify','before_obs')
        compose('exec','-T','db','pg_restore','-U','verify','--exit-on-error','-d','before_obs','/tmp/v13.dump')
      }
    }
    if (upgrade) {
      assert.equal(suite,'rel05')
      assert.ok(process.env.REL05_V9_JAR && jar && !seedV10)
      const old = await start('previous',process.env.REL05_V9_JAR,settings)
      const previousGateway=await start('previous-gateway',gatewayJar,{GATEWAY_PORT:'0',CHAT_API_URL:old})
      assert.equal(sql('select count(*) from flyway_schema_history where success'),'9')
      const registration=await fetch(previousGateway+'/api/auth/register',{
        method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:'legacytest',password})
      })
      assert.equal(registration.status,201)
      await stop(children.at(-1))
      await stop(children.at(-2))
      settings.APP_ADMIN_USERNAME=''
      settings.APP_ADMIN_PASSWORD=''
    }
    if (seedV10) {
      await start('schema10',jar,{...settings,SPRING_FLYWAY_TARGET:'10'})
      assert.equal(sql('select count(*) from flyway_schema_history where success'),'10')
      await stop(children.at(-1))
      seedV10(sql)
      compose('exec','-T','db','pg_dump','-U','verify','-Fc','-f','/tmp/v10.dump','verify')
    }
    const app = await start('app',jar,settings)
    assert.equal(sql('select count(*) from flyway_schema_history where success'), upgrade ? '10' : '14')
    await until(() => readFileSync(resolve(dir,'app.log'),'utf8').includes('ingestion consumer started'))
    const gateway = await start('gateway','gateway/target/support-api-gateway-0.1.0.jar',{
      GATEWAY_PORT:'0', CHAT_API_URL:app
    })
    await until(async () => (await (await fetch(gateway + '/actuator/health')).json()).status === 'UP')
    async function shortGateway() {
      const issuer = await start('short',jar,{ ...settings, DIAGNOSTICS_INSTANCE:'short', JWT_TTL:'PT10S',
        APP_ADMIN_USERNAME:'', APP_ADMIN_PASSWORD:'' })
      return start('short-gateway','gateway/target/support-api-gateway-0.1.0.jar',{
        GATEWAY_PORT:'0', DIAGNOSTICS_INSTANCE:'short-gateway', CHAT_API_URL:issuer
      })
    }
    const broker = async (path, data) => {
      const response = await fetch(url(port('mq',15672)) + '/api/' + path, {
        method:data ? 'POST' : 'GET', signal:AbortSignal.timeout(10000),
        headers:{ Authorization:'Basic ' + Buffer.from('verify:' + password).toString('base64'),
          'Content-Type':'application/json' }, body:JSON.stringify(data)
      })
      assert.ok(response.ok,'RabbitMQ ' + response.status)
      return response.json()
    }
    const rabbit = action => {
      assert.ok(['stop_app','start_app'].includes(action))
      compose('exec','-T','mq','rabbitmqctl',action)
    }
    async function rollback() {
      assert.ok(upgrade)
      await stop(children.at(-1))
      await stop(children.at(-2))
      const server=await start('rollback',process.env.REL05_V9_JAR,settings)
      return start('rollback-gateway',gatewayJar,{GATEWAY_PORT:'0',CHAT_API_URL:server})
    }
    async function restoreV10() {
      assert.ok(seedV10)
      // Isolate the restored schema from the V11 service, never connect an old reader to V11.
      await stop(children.at(-1))
      await stop(children.at(-2))
      compose('exec','-T','db','createdb','-U','verify','restored_acl')
      compose('exec','-T','db','pg_restore','--exit-on-error','-U','verify','-d','restored_acl','/tmp/v10.dump')
      return query=>compose('exec','-T','db','psql','-U','verify','-d','restored_acl','-Atc',query)
    }
    async function restoreVector() {
      assert.equal(retrieval,'ranked')
      await stop(children.at(-1))
      await stop(children.at(-2))
      const server=await start('vector',jar,{...settings,RAG_RETRIEVAL_MODE:'vector',RAG_CITATION_FILTER_ENABLED:'false'})
      return start('vector-gateway',gatewayJar,{GATEWAY_PORT:'0',CHAT_API_URL:server})
    }
    async function replica(write){
      assert.ok(aftercare)
      const name=write?'second':'readonly'
      const api=await start(name,jar,{...settings,AFT_WRITE:String(write),HOF_WRITE:String(!!handoff&&write),APP_ADMIN_USERNAME:'',APP_ADMIN_PASSWORD:''})
      return start(name+'-gateway',gatewayJar,{GATEWAY_PORT:'0',CHAT_API_URL:api})
    }
    async function restartObservations({database=false,enabled=true,previous=false,force=false}={}) {
      assert.equal(suite,'obs01')
      if (force) {
        const child=children.at(-2)
        const done=once(child,'exit')
        child.kill('SIGKILL')
        await done
      }
      await stop(children.at(-1))
      await stop(children.at(-2))
      if (database) {
        compose('restart','db')
        await until(()=>{try{return sql('select 1')==='1'}catch{return false}})
        settings.DATABASE_URL='jdbc:postgresql://'+host+':'+port('db',5432)+'/verify'
      }
      const name='obs'+children.length
      const archive=previous ? process.env.OBS_V13_JAR : jar
      const server=await start(name,archive,{...settings,RAG_OBSERVATIONS_ENABLED:String(enabled),
        APP_ADMIN_USERNAME:'',APP_ADMIN_PASSWORD:''})
      return start(name+'-gateway',gatewayJar,{GATEWAY_PORT:'0',CHAT_API_URL:server})
    }
    await test({ restartObservations, replica, restoreVector, restoreV10, gateway, password, sql, proxy, mode, shortGateway, broker, rabbit, dir, run,
      rollback, get databaseUrl() { return settings.DATABASE_URL } })
  } finally {
    proxy.resume()
    for (const child of children.reverse()) await stop(child)
    proxy.server.close()
    proxy.server.closeAllConnections()
    try { compose('down','-v') } finally { rmSync(dir,{recursive:true,force:true}) }
  }
}
