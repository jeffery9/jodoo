# AGNETS.md — jodoo Agent 指南

项目代号 **jodoo**（原 `odoo-core-jvm`），Java 根包 `jodoo.core`。本目录是**纯 Java + JVM 的最小 Odoo core 原型**：JDK 17、零第三方依赖（仅 `java.*` 与 `com.sun.net.httpserver`），用于验证「不生成模型 Java 类、模型可在运行时动态演进」的可行性。

## 1. 唯一验证入口

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh                                   # 编译 src + test，运行全套 91 用例
./run-tests.sh --filter ExprDomainTest --stack   # 按类名/方法名过滤，打印完整异常堆栈
./run-tests.sh --list                            # 列出全部用例
./run-tests.sh --quiet --json out-test/report.json
```

等价手工命令：

```bash
javac -d out src/jodoo/core/*.java
javac -d out-test -cp out $(find test -name '*.java')
java -cp out:out-test jodoo.core.test.TestRunner [options]
```

**约束**：任何生产代码改动都必须运行 `./run-tests.sh` 并确认全绿；新增行为必须补对应单测并在 `TestSuite.CLASSES` 注册。生产 `src/` 下不放 `main` 演示或自检入口，验证职责统一由 `TestRunner` 承担。

## 2. 目录与职责

| 路径 | 职责 |
| :--- | :--- |
| `src/jodoo/core/` | 17 个生产类，按元数据 / 运行时 / 表达式 / 存储 / 编解码 / HTTP 分层 |
| `test/jodoo/core/test/` | 零依赖 JUnit 风格框架（`Test`/`Before`/`After`/`Assert`/`TestRunner`/`Fixtures`/`TestSuite`）与 9 个测试类 |
| `run-tests.sh` | 一键编译与测试入口 |
| `out/`、`out-test/` | 编译产物与 JSON 报告 `out-test/report.json`，不纳入手工编辑 |

### 生产类地图

| 层 | 类 | 要点 |
| :--- | :--- | :--- |
| 元数据 | `FieldType`、`FieldDef`、`ModelDef`、`Model`、`Constraint` | `Model` 是**不可变元数据对象**，不是 Java 类型；`FieldDef.compute` 为运行时表达式字符串；`ModelDef` 表达 Odoo `_name`/`_inherit`/`_inherits` 三种声明 |
| 组合与演进 | `Registry`、`RegistryManager` | `Registry.compose` 解析 `_inherit`（扩展/原型/多父混入）、`_inherits` 代理字段与 related 传播，计算 rank 拓扑、triggers、o2m 反向触发器，检测继承/委托环；`RegistryManager` 用 `AtomicReference<Registry>` 原子发布新代，支持 `addModel`/`addFields`/`addInherits` 动态建模，严格校验名称与重复，失败发布不污染 defs |
| 运行时 | `Env`、`Call`、`Method`、`Store`、`MemoryStore` | `Env` 钉住单代 `Registry`，`bootstrap` 回填新增字段默认值并重算计算字段；`_inherits` 代理字段 create/write 透传至父记录，缺失链接时自动创建父记录，父字段变更传播至子计算字段；`Method` 为一等函数接口，`Call.invokeSuper` 实现方法链；`Env` 用 undo 日志实现事务回滚 |
| 语言与查询 | `Expr`、`Domain`、`Values` | `Expr` 解析算术/比较/逻辑/函数（`sum/count/len/abs/min/max/if`），`Domain` 求值前缀 `& \| !` 与叶谓词，`Values` 负责类型强制与点路径遍历 |
| 编解码与端点 | `Json`、`RpcServer` | 纯 JDK JSON 编解码；`/jsonrpc`（search_read/search/read/create/write/unlink/fields_get/invoke）、`/admin`（add_model 支持 inherit/inherits、add_field/add_fields/set_compute/add_constraint/add_inherits/get_models/get_fields）、`/health`；自省输出 `inherit`/`inherits`/`proxy`/`related` |

## 3. 核心不变量

1. **无模型类生成**：模型由 `Registry` 元数据合成，记录存于 `Store` 的通用 map，模型变更不需要 DDL 或 ClassLoader。
2. **代际隔离**：`Env` 创建时钉住一个 `Registry` 代；`RegistryManager` 发布新代后，在途 `Env` 仍按旧代执行。
3. **rank 顺序收敛**：`Env.flush` 按 `Registry.rankOf` 升序结算计算字段，再执行约束检查；循环依赖在 `Registry.compose` 阶段被拒绝。
4. **失败即回滚**：`create`/`write` 抛异常时 `abort()` 逆序执行 undo；动态发布先 compose 候选再提交，失败不改变 `generation`。
5. **零第三方依赖**：禁止引入 Maven/Gradle/JUnit 等外部库；测试框架亦为 JDK 原生实现。

## 4. 测试规划（9 个子系统，91 用例）

| 测试类 | 覆盖边界 |
| :--- | :--- |
| `MetadataTest` | 字段类型/构建器、模块合并与冲突、`_inherits` 代理、rank 拓扑与环检测、约束元数据 |
| `ValuesJsonTest` | 值强制转换/类型兼容、点路径遍历、JSON 编解码与转义/异常 |
| `ExprDomainTest` | 表达式全运算符与内置函数、Domain 前缀组合与点路径 any-match |
| `StoreCrudTest` | MemoryStore 隔离、CRUD、默认值、各类校验、查询投影、方法派发 |
| `ComputeConstraintTest` | 计算链、o2m 反向传播、约束回滚、bootstrap 重算、`invokeSuper` 边界 |
| `EvolutionTest` | 代际递增与不可变性、动态字段/计算/方法/约束/新模型、失败发布原子性、并发发布 |
| `DynamicSchemaTest` | 动态建模全能力：模型名校验、批量原子发布、默认值回填、关系字段、动态计算、默认值类型转换 |
| `InheritanceTest` | `_inherit` 扩展/原型/多父混入/多级链与环检测；`_inherits` 代理读写、自动建父、多委托与链式委托、related 计算传播、动态 addInherits |
| `RpcServerTest` | `/jsonrpc` 全方法、`/admin` 全动作（含 inherit/inherits）、`/health`、错误 400 与 server 存活 |

编写新测试时：使用 `@Test` 标注用例、`@Before`/`@After` 做隔离与清理、公共模型集统一放 `Fixtures`（**唯一 fixture 源**），通过 `Assert` 断言；不要用 `System.exit`。

## 5. 已知语义边界（当前设计，非缺陷隐藏）

- 动态新增字段的默认值在 `Env.bootstrap` 时回填历史行（幂等）；未执行 bootstrap 的 `Env` 仍按旧代视图读取，历史行缺失键返回 `null`。
- `_inherits` 多委托时若两个父模型存在同名字段，按 `inherits` 声明顺序先到先得，本地字段优先；代理字段不自动委托方法（与 Odoo 一致，方法继承走 `_inherit`）。
- 跨模型点路径依赖（如 `parent_id.name`）的**父字段变更尚未触发子模型计算**；当前触发覆盖同模型根关系变化、o2m 反向传播，以及 `_inherits` 代理字段的 related 传播。
- 原型继承在模块定义顺序上要求父模型及其扩展先于子模型登记；`RegistryManager` 尚无删除模型/字段或撤销 `_inherits` 的 API。
- 内存存储、无 ACL/记录规则、无 Python 转译器；计算规则使用内置 `Expr` DSL 而非编译 Java/Python 源码。
