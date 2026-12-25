import {isolated} from '../v1.1/environment.mjs'
import {clients} from '../v1.1/session.mjs'
import {services} from '../v2.2/services.mjs'
import {verify} from '../../frontend/test/ux-browser.mjs'

const demo = await services()
try {
  await isolated('fixed', async env => {
    env.proxy.resume()
    const {api,user} = await clients(env)
    demo.bind(env.sql("select tenant_id||'/'||id from app_user where username='verifyalice'"),true)
    const session = await api('/sessions',user,{},201)
    const other = await api('/sessions',user,{},201)
    await verify(env.gateway,user,session.id,demo,other.id)
  }, {...demo,suite:'hof01',retrieval:'ranked'})
} finally { demo.close() }
