# 第二轮阶段检查

每题一轮，扩词融合、连续评分取同次检索前六位，覆盖取实际送模集合。仅比较处理阶段，无法单独归因每个特征。噪声计全部实际片段，必要命中仅计可答题。

## [tune ret079b440fa39c4a](evidence/tune-ranked-ret079b440fa39c4a.jsonl)

|阶段|必要命中|相关片段|无关/实际|漏项|
|---|---|---|---|---|
|vector|30/30|32|184/216|无|
|fused|30/30|32|124/156|无|
|ranked|30/30|32|124/156|无|
|sent|30/30|30|1/31|无|

生成 31/36 轮，输入 6629 Token。未生成轮次 unknown1 insufficient、unknown2 insufficient、unknown4 insufficient、unknown5 insufficient、unknown6 insufficient。

## [regression ret076ce3c858079a](evidence/regression-ranked-ret076ce3c858079a.jsonl)

|阶段|必要命中|相关片段|无关/实际|漏项|
|---|---|---|---|---|
|vector|19/20|19|116/135|hold-code2|
|fused|20/20|20|84/104|无|
|ranked|20/20|20|84/104|无|
|sent|20/20|20|3/23|无|

生成 23/24 轮，输入 4896 Token。未生成轮次 hold-unknown1 insufficient。
