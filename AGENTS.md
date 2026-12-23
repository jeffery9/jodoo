# AGENTS.md — jodoo Agent 指南

项目代号 **jodoo**（原 `odoo-core-jvm`），Java 根包 `jodoo.core`。本目录是**纯 Java + JVM 的最小 Odoo core 原型**：JDK 17、零第三方依赖（仅 `java.*` 与 `com.sun.net.httpserver`），用于验证「不生成模型 Java 类、模型可在运行时动态演进」的可行性。

## 1. 唯一验证入口

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh                                   # 编译 src + test，运行全套 300 用例
./run-tests.sh --filter ExprDomainTest --stack   # 按类名/方法名过滤，打印完整异常堆栈
./run-tests.sh --list                            # 列出全部用例
./run-tests.sh --quiet --json out-test/report.json
```

等价手工命令：

```bash
javac -d out $(find src -name '*.java')
javac -d out-test -cp out $(find test -name '*.java')
java -cp out:out-test jodoo.core.test.TestRunner [options]
```

**约束**：任何生产代码改动都必须运行 `./run-tests.sh` 并确认全绿；新增行为必须按 §4.1 在 `features/*.feature` 撰写 Gherkin 场景，并以 TDD 红→绿→重构循环落实为 Java 单测、在 `TestSuite.CLASSES` 注册。生产 `src/` 下不放 `main` 演示或自检入口，验证职责统一由 `TestRunner` 承担。

## 2. 目录与职责

| 路径 | 职责 |
| :--- | :--- |
| `src/jodoo/core/` | 16 个阶段 0 基线类平铺；`src/jodoo/core/meta/`、`orm/`、`runtime/`、`module/`、`ir/`、`res/` 为阶段 1–6 增量分包（共 40 个新类，生产类合计 56 个）；目标子包与依赖方向见 §6.1 |
| `test/jodoo/core/test/` | 零依赖 JUnit 风格框架（`Test`/`Before`/`After`/`Assert`/`TestRunner`/`Fixtures`/`TestSuite`）与 10 个核心测试类；`test/jodoo/core/orm/`、`runtime/`、`module/`、`meta/`、`ir/`、`res/` 为镜像分包测试（含纯 JDK 内存 JDBC 驱动桩 `FakeJdbc`） |
| `test/jodoo/core/bdd/` | 15 个 `*BddTest` 类与 `features/*.feature` 1:1 对应，共享 `BddSupport`（运行时构造器与记录辅助）；每个类只使用本特性所需的 helper 与断言 |
| `features/` | Gherkin BDD 行为规格（`dynamic_schema`/`inheritance`/`orm`/`meta_model`/`xmlid`/`modules`/`rpc`/`ir_ui_view`/`ir_ui_menu`/`ir_actions`/`res_partner`/`res_company`/`res_users_groups`/`res_misc`/`ir_module` 十五份 `.feature`）；仅作规格与解读依据，不解析、不执行、不引入第三方运行器 |
| `run-tests.sh` | 一键编译与测试入口 |
| `out/`、`out-test/` | 编译产物与 JSON 报告 `out-test/report.json`，不纳入手工编辑 |

### 生产类地图

| 层 | 类 | 要点 |
| :--- | :--- | :--- |
| 元数据 | `FieldType`、`FieldDef`、`ModelDef`、`Model`、`Constraint`、`Method` | `Model` 是**不可变元数据对象**，不是 Java 类型；`FieldDef.compute` 为运行时表达式字符串；`FieldType` 含 `REFERENCE`（Odoo `model,id` / `[model, id]`）与 `HTML`/`DATETIME`/`BINARY`/`IMAGE`/`JSON`；`ModelDef` 表达 Odoo `_name`/`_inherit`/`_inherits`、`abstractModel`（AbstractModel / mixin）与 `_rec_names_search`；`Model.isMixin()` 与 `Model.mixins()` 暴露抽象性与抽象父链 |
| 组合与演进 | `Registry`、`RegistryManager` | `Registry.compose` 解析 `_inherit`（原地扩展/原型/多父混入，扩展可附加 mixin）、`_inherits` 代理字段与 related 传播，计算 rank 拓扑、triggers、o2m 反向触发器，检测继承/委托环；抽象性由声明决定、不随继承传递，mixin 计算在具体宿主解析，拒绝把 mixin 作为 comodel 或委托目标；`Registry.defs()` 暴露声明级 defs；`RegistryManager` 用 `AtomicReference<Registry>` 原子发布新代，维护 `base → module → dynamic` 三层 defs，支持 `withMetaModels`/`withIrModels`/`withResModels` opt-in 注入基础设施、`setModuleDefs`/`rollback`/`replaceDeclarativeDefs`/`rollbackTo`/`addDeclaration` 与 `addModel`/`addMixin`/`addFields`/`addInherits`/`applyMixin` 动态建模，失败发布不污染 defs |
| 运行时 | `Call`、`Store`、`MemoryStore` | `Method`（元数据层）为一等函数接口，`Call.invokeSuper` 实现方法链；`Model.invoke` 从顶层方法层发起调用；`Store`/`MemoryStore` 提供通用记录存储 |
| 语言与查询 | `Expr`、`Domain`、`Values` | `Expr` 解析算术/比较/逻辑/函数（`sum/count/len/abs/min/max/if`），`Domain` 求值前缀 `& \| !` 与叶谓词，`Values` 负责类型强制、点路径遍历与 `parseReference`（`model,id` / `[model, id]`） |
| 编解码与端点 | `Json`、`RpcServer` | 纯 JDK JSON 编解码；`/jsonrpc`（search_read/search/search_count/read_group/name_get/name_search/browse/read/create/write/unlink/fields_get/invoke、xmlid 方法 `ref`/`xmlid_to_res_id`/`xmlid_to_res_model_res_id`/`get_object_reference`/`get_xml_id`/`register_xmlid`/`unlink_xmlid`，支持 `kwargs` 的 order/offset/limit/active_test/groupby/aggregates）、`/admin`（add_model 支持 inherit/inherits/abstract/rec_name、add_mixin/apply_mixin、add_field/add_fields/set_compute/add_constraint/add_inherits/get_models/get_fields，启用元模型后另支持 get_meta_models/define_model/meta_sync/meta_reload，启用 IR 后另支持 get_ir_models/get_view/load_menus/get_action/get_bindings/sync_ir_modules，启用 res 后另支持 get_res_models/sync_groups/has_group）、`/health`；自省输出 `abstract`/`mixins`/`rec_name`/`inherit`/`inherits`/`proxy`/`related`/`ondelete`/`store`；自省逻辑抽至 `ModelIntrospector` |
| 元模型（`jodoo.core.meta`） | `MetaModelDefs`、`MetaModelCodec`、`MetaModel`、`MetaModelMutations`、`MetaAdmin`、`ModelIntrospector` | `MetaModelDefs` 以 `ModelDef` 声明 `ir.model`/`ir.model.fields`/`ir.model.constraint`/`ir.model.data`（`RegistryManager.withMetaModels` 注入；前三者为声明模型，由 `MetaAdmin` 路由到声明演进，`ir.model.data` 为普通数据模型）；`MetaModelCodec` 实现 `ModelDef ↔ 元模型行` 双向编解码（含 inherit/inherits/abstract/rec_name/字段全属性/constraints/默认值 JSON 编码）；`MetaModel.sync`/`describe`/`defineModel`/`defineField`/`reload` 按声明级 defs 幂等投影并从非 base 行重放声明；`MetaModelMutations` 将 ir.model* 记录 create/write/unlink 转为单次声明原子替换；`MetaAdmin` 将 `/jsonrpc` 与 `/admin` 接到元模型服务；`ModelIntrospector` 负责只读自省 |
| IR 基础设施层（`jodoo.core.ir`） | `IrDefs`、`IrModuleDefs`、`IrModuleService`、`ViewService`、`MenuService`、`ActionService`、`IrAdmin` | `IrDefs` 声明 `ir.ui.view`、`ir.ui.menu`、`ir.actions.actions`/`act_window`/`act_window.view`/`act_window_close`/`act_url`/`client`/`server`/`report`/`todo`，`IrModuleDefs` 声明 `ir.module.category`/`ir.module.module`/`ir.module.module.dependency`/`ir.module.module.exclusion`（随 `RegistryManager.withIrModels` opt-in 注入 baseDefs）；`ViewService` 用 JDK DOM/XPath 实现默认视图选择、arch 校验与 `inside`/`after`/`before`/`replace`/`attributes` 视图继承（禁用外部实体）；`MenuService` 实现递归 `complete_name`、父环检测与 `load_menus` 树（app_id/action/xmlid/active 过滤）；`ActionService` 实现 `_compute_views` 优先级、动作描述符、xmlid 解析与 `binding_model_id` 绑定发现；`IrModuleService` 实现目录投影、父环/唯一约束、`xml_id` 与依赖/排除派生状态、待执行状态按钮与 `all_dependencies`；`IrAdmin` 提供 create/write 校验、语义 RPC 与 `/admin` 端点 |
| Odoo base res 层（`jodoo.core.res`） | `ResDefs`、`PartnerService`、`CompanyService`、`GroupService`、`UserService`、`ResAdmin` | `ResDefs` 声明 Odoo 19 `base` 模块全部 29 个 `res.*` 与 `change.password.*` 模型，另加 `format.address.mixin`/`format.vat.label.mixin` 两个 AbstractModel（随 `RegistryManager.withResModels` opt-in 注入 baseDefs，受元模型 `state=base` 保护）；`PartnerService` 实现 contact 必填名、父链环检测、`complete_name`、`commercial_partner_id`、`contact_address` 与 `is_company`/`company_type` 联动；`CompanyService` 实现公司父子 `parent_path`/`root_id` 与 partner 地址双向镜像；`GroupService` 实现 `implied_ids` 环检测、传递闭包 `all_implied_ids`/`all_implied_by_ids`/`implied_by_ids`、`all_group_ids` 与 `share` 同步；`UserService` 实现 `login` 大小写不敏感唯一、`company_ids` 一致性与 `has_group`；`ResAdmin` 提供 create/write 校验、派生字段同步、语义 RPC 与 `/admin` 端点 |
| ORM 层（`jodoo.core.orm`） | `Env`、`Query`、`RecordSet`、`ReadGroup`、`OnDelete`、`XmlIds` | `Env` 钉住单代 `Registry`，`bootstrap` 回填新增字段默认值并重算计算字段（跳过抽象模型），执行 create/write/unlink/search/readGroup/name_get/name_search/invoke/ref、undo 日志事务；抽象模型拒绝记录操作；`_inherits` 代理字段 create/write 透传至父记录，缺失链接时自动创建父记录，父字段变更传播至子计算字段；`OnDelete` 定义 `RESTRICT`/`SET_NULL`/`CASCADE`（Odoo 默认 m2o/m2m 为 `SET_NULL`、o2m 为 `CASCADE`）；`Query` 实现 active_test、order（含点路径）、offset/limit；`RecordSet` 为不可变 `(env, model, ids)`，支持 browse/exists/ensureOne/filtered/filteredDomain/sorted/mapped/集合运算/name_get/name_search/search/readGroup/invoke；`ReadGroup` 实现 groupby 与 sum/avg/min/max/count 聚合；`XmlIds` 以 `ir.model.data` 实现 Odoo 外部标识（register/ref/objectReference/externalId/unlink/forget，`noupdate` 粘性保护） |
| 连接池与 JDBC 存储（`jodoo.core.runtime`） | `PoolConfig`、`PoolStats`、`PoolEntry`、`PooledConnection`、`ConnectionValidator`、`ConnectionPool`、`JdbcStore` | `ConnectionPool` 为纯 `java.sql` 连接池：`minIdle`/`maxSize`、公平等待与借用超时、idleTimeout/maxLifetime 驱逐（含后台 evictor）、`isValid`/`validationQuery` 校验、致命 SQLState 回收、生命周期指标；`PooledConnection` 以动态代理将 `close()` 转为归还；`JdbcStore` 以 `(model,id)+JSON 文本` 表实现无 DDL 的 `Store`，序列与显式 id 同步 |
| 业务模块层（`jodoo.core.module`） | `ModuleManifest`、`ModuleState`、`ModuleInfo`、`ModuleGraph`、`ModuleSpec`、`ModuleManager`、`ModuleMetaAdmin`、`ModuleAdmin` | 仿 Odoo `__manifest__.py` 的模块声明（name/version/summary/short_desc/description/author/license/category/application/depends/excludes/auto_install/models/data）；`ModuleGraph` 拓扑排序与缺失/环依赖检测；`ModuleManager` 负责 register/update/install/enable/uninstall/disable/upgrade/installAuto、初始化数据写入与失败回滚、反向依赖保护，并通过 `onChange` 通知元数据监听者；`ModuleMetaAdmin` 将模块目录投影到 `ir.module*`（Category 层级、依赖/排除行、派生状态与 xml_id）并将 `button_immediate_*` 桥接到生命周期；`ModuleAdmin` 将 `/admin` 模块动作映射到管理器 |

## 3. 核心不变量

1. **无模型类生成**：模型由 `Registry` 元数据合成，记录存于 `Store` 的通用 map，模型变更不需要 DDL 或 ClassLoader。
2. **代际隔离**：`Env` 创建时钉住一个 `Registry` 代；`RegistryManager` 发布新代后，在途 `Env` 仍按旧代执行。
3. **rank 顺序收敛**：`Env.flush` 按 `Registry.rankOf` 升序结算计算字段，再执行约束检查；循环依赖在 `Registry.compose` 阶段被拒绝。
4. **失败即回滚**：`create`/`write` 抛异常时 `abort()` 逆序执行 undo；动态发布先 compose 候选再提交，失败不改变 `generation`。
5. **零第三方依赖**：禁止引入 Maven/Gradle/JUnit 等外部库；测试框架亦为 JDK 原生实现。
6. **模块边界**：core 不硬编码业务模型，业务模块不绕过 `Env` 直写 `Store`；Java 包依赖单向无环（见 §6）。
7. **抽象模型边界**：mixin 仅贡献元数据（字段/方法层/约束/`_inherits` 链接），不持有记录、不作为 comodel 或委托目标；抽象性不随 `_inherit` 传递给具体子类。
8. **引用完整性与事务**：`unlink` 先按 o2m 的 `ondelete` 处理子记录，再处理外部 m2o/m2m 引用；`RESTRICT` 抛异常后整个 `Env` undo 日志回滚；`inTransaction` 提供显式原子边界。
9. **连接生命周期**：借出的 JDBC 连接是代理，其 `close()` 只归还池而不关闭物理连接；物理连接仅在驱逐、校验失败或池关闭时销毁；`Store` 实现不绕过 `Env` 自行定义事务边界。
10. **模块生命周期**：模块安装/升级/卸载以单个 `Registry` 代原子发布；缺失依赖、继承环、反向依赖与初始化数据失败均不改变 `generation` 与已安装集合；`Env` 的代际钉住在模块切换期间保持有效。
11. **元模型同构**：启用元模型后，`ir.model` / `ir.model.fields` / `ir.model.constraint` 记录与声明级 `ModelDef` 双向同构；`sync` 幂等投影、`reload` 从非 base 行重放声明；对元模型记录的 create/write/unlink 转为单次 `Registry` 代原子替换，失败回滚到旧代且不改变元模型行；Java 方法层只存于 baseDefs，不序列化进元模型。
12. **外部标识稳定性**：`ir.model.data` 的 `(module, name)` 唯一，未加模块前缀的 xmlid 归属 `__main__`；`register` 为幂等 upsert，重指向受 `noupdate` 保护且 `noupdate` 只增不减；`env.ref` 校验目标记录仍存在；模块 `data` 的 xmlid 安装时登记、升级时按 `noupdate` 决定是否重写目标、卸载时随目标记录一并清理。
13. **IR 界面与动作一致性**：`ir.ui.view` 的组合 arch 由根视图按继承深度、优先级与 id 确定性应用活跃 `extension` 视图的 xpath 规格；`primary` 模式继承视图以最近主视图为基底再应用自身规格；`ir.ui.menu` 的 `complete_name` 与 `load_menus` 由活跃父链与 `action` 引用（`REFERENCE`）决定，父链成环被拒绝、父菜单 `ondelete=restrict`；`ir.actions.act_window` 的 `views` 按 `view_ids` → `view_id` → `view_mode` 顺序合并，`view_mode` 禁止重复与空白，每条 action 的 `(act_window_id, view_mode)` 唯一，删除 action 级联清除视图绑定。IR 声明随 `baseDefs` 受元模型 `state=base` 保护，`meta_reload` 不丢失。
14. **Odoo base res 一致性**：`res.users` 经 `_inherits` 委托 `res.partner`（`name`/`email`/`phone` 等代理字段读写透传），`login` 大小写不敏感唯一、`company_id` 必属于 `company_ids`；`res.company` 与 `partner_id` 地址双向镜像，`parent_id` 为 `restrict`，`partner_id` 不可删除；`res.partner` 的 `type=contact` 必须有 `name`，`is_company` 与 `company_type` 联动，`commercial_partner_id` 指向父链顶层公司，`contact_address` 遵循 `res.country.address_format`；`res.groups.implied_ids` 传递闭包与环检测由 `GroupService` 维护，用户 `has_group` 包含隐含组，`share` 反映是否属于 `base.group_user`。res 声明随 `baseDefs` 受元模型 `state=base` 保护，`meta_reload` 不丢失。
15. **ir.module* 目录一致性**：`ir.module.category`/`ir.module.module`/`ir.module.module.dependency`/`ir.module.module.exclusion` 与 `ModuleManager` 目录双向联动——`register`/`update`/`install`/`uninstall`/`upgrade` 成功后经 `onChange` 幂等投影，`ir.module.module` 的 `state` 与已安装集合一致，待执行态（`to install`/`to remove`/`to upgrade`）由状态按钮维护并在实际安装状态变化时收敛；依赖/排除行的目标与 `state` 由 `name` 对应的 `ir.module.module` 派生（无对应行时为 `unknown`），`ir.module.category.xml_id` 取自 `ir.model.data`；`button_immediate_*` 驱动真实生命周期并受反向依赖保护。ir.module* 声明随 `baseDefs` 受元模型 `state=base` 保护，`meta_reload` 不丢失。

## 4. 测试规划（19 个子系统 + 15 份 Gherkin 规格，300 用例）

| 测试类 | 覆盖边界 |
| :--- | :--- |
| `test/jodoo/core/bdd/`（15 个 `*BddTest` + `BddSupport`） | 按 `features/*.feature` 1:1 拆分：`DynamicSchemaBddTest`、`InheritanceBddTest`、`OrmBddTest`、`MetaModelBddTest`、`XmlidBddTest`、`ModulesBddTest`、`RpcBddTest`、`IrUiViewBddTest`、`IrUiMenuBddTest`、`IrActionsBddTest`、`ResPartnerBddTest`、`ResCompanyBddTest`、`ResUsersGroupsBddTest`、`ResMiscBddTest`、`IrModuleBddTest`；共 76 个 `@Test`，覆盖动态 schema、继承与方法链、ORM 计算/约束/Domain、元模型演进、xmlid、模块依赖、JSON-RPC 与 `/admin`、视图继承、菜单树、动作族、`res.*` 全族与 `ir.module*` 目录联动；`BddSupport` 仅提供共享运行时构造器与记录辅助，不含用例 |
| `MetadataTest` | 字段类型/构建器、模块合并与冲突、`_inherits` 代理、rank 拓扑与环检测、约束元数据 |
| `ValuesJsonTest` | 值强制转换/类型兼容、点路径遍历、JSON 编解码与转义/异常 |
| `ExprDomainTest` | 表达式全运算符与内置函数、Domain 前缀组合与点路径 any-match |
| `StoreCrudTest` | MemoryStore 隔离、CRUD、默认值、各类校验、查询投影、方法派发 |
| `ComputeConstraintTest` | 计算链、o2m 反向传播、约束回滚、bootstrap 重算、`invokeSuper` 边界 |
| `EvolutionTest` | 代际递增与不可变性、动态字段/计算/方法/约束/新模型、失败发布原子性、并发发布 |
| `DynamicSchemaTest` | 动态建模全能力：模型名校验、批量原子发布、默认值回填、关系字段、动态计算、默认值类型转换 |
| `InheritanceTest` | `_inherit` 扩展/原型/多父混入/多级链与环检测；`_inherits` 代理读写、自动建父、多委托与链式委托、related 计算传播、动态 addInherits |
| `MixinTest` | AbstractModel 不可实例化、原型/扩展继承 mixin、mixin 计算依赖宿主字段、多 mixin 顺序与 super 链、嵌套 mixin、mixin 携带 `_inherits`、非法引用拒绝、动态 addMixin/applyMixin 与回填 |
| `OrmTest`（`jodoo.core.orm`） | RecordSet 基本操作与集合运算、Query active_test/order/offset/limit、like 通配符与 `=?`、read_group 聚合、ondelete 级联/置空/拒绝、m2m 关系、非存储计算字段、name_get/name_search、显式事务回滚 |
| `ConnectionPoolTest`（`jodoo.core.runtime`） | 配置校验、DriverManager 借还复用、maxSize 与超时、并发借用、idleTimeout/maxLifetime/后台驱逐、validationQuery、致命 SQLState 回收、优雅关闭、统计快照、创建失败恢复、JdbcStore 与 Env 集成及跨池持久化（基于纯 JDK `FakeJdbc`） |
| `XmlIdTest`（`jodoo.core.orm`） | `ir.model.data` 计算列、register/ref/反查、`noupdate` 粘性与重指向保护、非法标识与目标拒绝、unlink/forget、模块 data xmlid 安装/升级/卸载、xmlid JSON-RPC 端点、未注册元模型快速失败 |
| `ModuleManagerTest`（`jodoo.core.module`） | 注册/按需安装、依赖拓扑单次代际发布、缺失与环依赖拒绝、初始化数据与幂等、反向依赖保护与逆序卸载、升级与默认值回填、auto_install、失败整体回滚、动态演进共存、Env 代际钉住、enable/disable 别名及 `/admin` 模块端点 |
| `MetaModelTest`（`jodoo.core.meta`） | 元模型自描述与 CRUD、codec 全属性往返、sync 幂等投影、defineModel 与计算字段、字段/模型记录 create-write-unlink 演进、reload 重放与 Java 方法层保留、base 声明保护、失败回滚、describe 纯函数与代际钉住 |
| `MetaRpcTest`（`jodoo.core.meta`） | 启用元模型的 `/jsonrpc` 元模型读与 create/write/unlink 驱动演进、非法声明 400 且 generation 不变、`/admin` get_meta_models/define_model/meta_sync/meta_reload |
| `IrModelTest`（`jodoo.core.ir`） | IR 模型声明与 `ir.model` 投影、默认视图优先级、xpath 五种 position 与嵌套继承顺序、arch/环/非法 locator 校验、菜单 `complete_name`/`load_menus`/父环与 restrict、act_window `views` 优先级与字段校验、动作族描述符与 xmlid 解析、绑定发现、模块 data 安装、JSON-RPC 与 `/admin` 端点、`meta_reload` 保留 |
| `IrModuleTest`（`jodoo.core.ir`） | `ir.module*` 声明完整性（states/rec_name/ondelete/元模型投影）、`ModuleManager` 回调自动投影与幂等、类别层级/`xml_id` 与父环、类别路径与模块关联、依赖/排除唯一性与派生状态、待执行状态按钮、`button_immediate_*` 驱动与反向依赖保护、`all_dependencies`、`/admin sync_ir_modules`、`ModuleManifest.excludes` 校验 |
| `ResModelTest`（`jodoo.core.res`） | 29 个 res.* 声明与元模型投影、扩展字段类型、partner 层级/`complete_name`/父环/`commercial_partner_id`/`contact_address`/`company_type` 联动/contact 约束/`_rec_names_search`、company 伙伴镜像与 `parent_path`/`root_id`/restrict、user `_inherits` 代理/`login` 唯一/公司一致性/`has_group`/`share`、group `implied_ids` 传递闭包与环检测/`full_name`、国家/货币/银行/设备/瞬态模型、JSON-RPC 与 `/admin` 端点、`meta_reload` 保留 |
| `RpcServerTest` | `/jsonrpc` 全方法（含 kwargs 与 ORM 查询 API）、`/admin` 全动作（含 inherit/inherits/abstract/mixin）、`/health`、错误 400 与 server 存活 |

编写新测试时：使用 `@Test` 标注用例、`@Before`/`@After` 做隔离与清理、公共模型集统一放 `Fixtures`（**唯一 fixture 源**），通过 `Assert` 断言；不要用 `System.exit`。

### 4.1 BDD（Gherkin 规格）与 TDD 开发约定

本项目以 **Gherkin 描述行为、TDD 落实实现**：先在 `features/*.feature` 用标准 Gherkin 撰写行为规格，解读场景语义后再以 Java 单测按红→绿→重构循环实现与验证。

**Gherkin 规格解读规范**

1. **纯规格、不执行**：`.feature` 是供人与 Agent 阅读的行为契约，不引入 Cucumber/Gherkin 解析器，也不自研执行器或步骤绑定；受 §3 第 5 条「零第三方依赖」约束，验证统一由 `TestRunner` 执行 Java 用例。
2. **关键字语义**：`Feature` 给出一个功能单元及其价值；`Background` 给出该 Feature 下每个 `Scenario` 共享的前置条件；`Scenario` 以 `Given`（前置状态）→ `When`（触发动作）→ `Then`（可观察结果）表达单一行为；`And`/`But` 延续前一步关键字；`Scenario Outline` + `Examples` 用表格参数化同一行为；`| ... |` 数据表承载结构化输入。注释以 `#` 起首。
3. **场景来源**：场景必须追溯到 §3 核心不变量或明确的 Odoo 语义（`_inherit`/`_inherits`、mixin、ondelete、代际隔离、`noupdate` 等），不接受仅描述内部实现细节的场景。
4. **场景矩阵**：每个新增行为至少覆盖正常路径、边界条件与失败/回滚路径；涉及代际发布、模块生命周期或元模型变更时，必须同时断言失败后 `generation` 不变、既有数据不被污染。
5. **场景与用例映射**：每份 `features/<name>.feature` 对应 `test/jodoo/core/bdd/<Name>BddTest` 一个测试类，每个 `Scenario`（Outline 的每个 Examples 行）对应其中一个 `@Test` 方法；`@Test("Given ...; when ...; then ...")` 用英文复述该场景，`Assert` 表达可观察结果，共享构造器与记录辅助下沉到 `BddSupport`。跨子系统行为单列集成测试，公共模型集仍只来自 `Fixtures`。

**TDD 循环（红 → 绿 → 重构）**

1. **解读与红灯**：阅读 `.feature` 场景，按 Given/When/Then 写出对应 Java 用例并注册 `TestSuite.CLASSES`，运行 `./run-tests.sh --filter <TestClass>[.<method>] --stack`；新行为缺口必须表现为断言失败（红灯）而非编译错误，若编译需要新类型或签名仅引入最小声明。
2. **绿灯**：以最小生产实现使该场景通过，并核对语义是否符合 Odoo（如非 `noupdate` 的 xmlid 允许重指向、重复模型主定义拒绝）；重复过滤运行至绿灯。
3. **重构**：保持全绿前提下整理结构、拆协作者与导入，核对 §6.1 包边界、无环依赖与准入规则；每步重构后运行 `./run-tests.sh`。
4. **提交门禁**：只在全绿状态提交；同一功能单元的 Gherkin 场景、TDD 用例与生产实现同单元提交，不留红灯提交；提交消息采用英文 Conventional Commits 格式（`type: Description`）。

## 5. 已知语义边界（当前设计，非缺陷隐藏）

- 动态新增字段的默认值在 `Env.bootstrap` 时回填历史行（幂等）；未执行 bootstrap 的 `Env` 仍按旧代视图读取，历史行缺失键返回 `null`。
- `_inherits` 多委托时若两个父模型存在同名字段，按 `inherits` 声明顺序先到先得，本地字段优先；代理字段不自动委托方法（与 Odoo 一致，方法继承走 `_inherit`）。
- 跨模型点路径依赖（如 `parent_id.name`）的**父字段变更尚未触发子模型计算**；当前触发覆盖同模型根关系变化、o2m 反向传播，以及 `_inherits` 代理字段的 related 传播。
- mixin 的 `_inherit` 父链可被乱序声明（由 `byTarget` 统一解析），但具体原型继承仍要求父模型及其扩展先于子模型登记；`RegistryManager` 尚无删除模型/字段或撤销 `_inherits` 的 API。
- mixin 的 `abstract` 只由定义声明决定，`Model.mixins()` 返回完整抽象祖先链；mixin 上的计算表达式与约束在具体宿主模型的字段上下文中解析，抽象模型本身不计算 rank/trigger。
- 存储可选 `MemoryStore` 或 `JdbcStore`（经 `ConnectionPool` 借用标准 JDBC 连接，表结构为通用 `(model,id,data)` 与序列，无需按模型 DDL）；`JdbcStore` 在同 JVM 内以 `synchronized` 保证 put/nextId 原子性，跨进程并发需数据库级 upsert/序列；`Env` 的 undo 日志仍是事务边界，而非数据库事务。
- 无 ACL/记录规则、无 Python 转译器；计算规则使用内置 `Expr` DSL 而非编译 Java/Python 源码。
- `MANY2MANY` 以记录内 id 列表存储，不自动维护反向 `inverse` 字段（关系表对称同步待实现）；`ondelete` 在删除时传播，不由数据库外键执行。
- 业务模块可用 Java `ModuleManifest`/`ModelDef` 声明（支持方法层）或 `/admin register_module` 的 JSON 声明（仅字段/模型/约束/初始化数据，不支持 Java 方法体）；模块卸载仅删除其 `data` 创建的记录，不级联清理用户在此模块模型上创建的记录，也不传播 `ondelete`。
- `ir.model.data` 随元模型族 opt-in（`RegistryManager.withMetaModels` / `RpcServer(..., true)`）；未启用时 `XmlIds` 与 `Env.ref` 快速失败，模块 `data` 含 `xml_id`/`id` 时安装亦需启用元模型；`Values.path` 首段支持 `id` 伪字段（Domain 可按 `id` 过滤），`XmlIds` 内部按 `store.get` 读单行；模块升级只重载带 xmlid 的数据行。
- 元模型为 opt-in（`RegistryManager.withMetaModels` / `RpcServer(..., true)`），默认关闭以保持既有内核模型数不变；`base` 声明投影为 `state=base` 的只读元模型行，禁止通过元模型删除或改写，可追加扩展字段覆盖属性；约束所需 Java 方法体与计算表达式以外的自定义方法仍只能来自 baseDefs，元模型声明的约束若引用不存在的方法会在 `Env.flush` 报错；`reload` 仅重放非 base 行，调用前应先 `sync` 以免丢失未投影的动态声明。
- Odoo base `res.*` 为 opt-in（`RegistryManager.withResModels` / `RpcServer(..., true, true, true)`，隐式启用元模型与 IR），需构造 `new MetaAdmin(mgr, store)` 或启用 RPC 以投影到 `ir.model`；`res.company` 创建未给 `partner_id` 时自动创建伙伴，`res.users` 经 `_inherits` 代理 `res.partner`；派生字段（`commercial_partner_id`/`contact_address`/公司镜像/组闭包/`share`/`sanitized_acc_number`）由 `ResAdmin` 协调服务同步，直接调用 `Env.create`/`Env.write` 仅触发声明式约束（contact 必填名、login 唯一、父环、组环、公司一致性），不自动刷新派生字段；无 ACL/记录规则、无密码哈希、无货币汇率换算与语言翻译；
- IR 基础设施为 opt-in（`RegistryManager.withIrModels` / `RpcServer(..., true, true)`，隐式启用元模型），需构造 `new MetaAdmin(mgr, store)` 或启用 RPC 以将 base 声明投影到 `ir.model`；`ir.ui.view` 继承仅支持 `inside`/`after`/`before`/`replace`/`attributes` 与 XPath 定位，无 `arch_fs`、翻译及前端 postprocess；`ir.ui.menu` 无 `res.groups` 可见性过滤与 `web_icon_data` 附件；`ir.actions.server` 仅存储 `state`/`code`/`model_id`，不执行 Python 代码；动作子类型采用原型继承各自存储，故 `ir.ui.menu.action` 与 `ir.actions.todo.action` 使用 `REFERENCE`（`model,id`）而非共享 `ir.actions.actions` 序列。
- `ir.module*` 随 IR 一起 opt-in，所有派生字段（`xml_id`、`depend_id`/`exclusion_id`、依赖/排除行 `state`）由 `IrModuleService.sync` 协调同步，直接 `Env.create`/`Env.write` 仅触发声明式约束（类别父环、模块 `name` 唯一、link `(module_id, name)` 唯一、selection 校验）；`ir.module.category` 的层级由 `ModuleManifest.category` 的 `" / "` 路径近似（Odoo 中以类别 xmlid 关联），`ir.module.module.country_ids` 与 `ir.module.category.privilege_ids` 等指向 `res.*` 的关系字段因 `withIrModels` 不加载 `res.*` 而未声明；`button_immediate_*` 仅作用于已注册模块，不执行 Python 或外部模块扫描。

## 6. 模块化要求

模块化分两层：**Java 代码组织模块化**（工程依赖结构）与**业务模块模块化**（Odoo 领域结构）。两者相互独立：前者约束源码分层与依赖方向，后者约束业务能力的归属与加载顺序。禁止把业务模型写进 core，也禁止业务模块绕过 core 自行定义机制。

### 6.1 Java 代码组织的模块化

**目标包结构**：`src/jodoo/core/` 平铺的 16 个类视为阶段 0 基线；**新增生产类必须先落到目标子包**，存量类按 `meta → orm → expr → runtime → http` 顺序增量迁移，每次迁移后全量回归。阶段 1 落地 `jodoo.core.orm.{Env,Query,RecordSet,ReadGroup,OnDelete,XmlIds}`（由根包 `Env`、原 `meta.OnDelete` 与原 `runtime.{Query,RecordSet,ReadGroup}` 统一迁入，并新增外部标识服务 `XmlIds`，ORM 能力独立成包），阶段 2 落地 `jodoo.core.runtime.{PoolConfig,PoolStats,PoolEntry,PooledConnection,ConnectionValidator,ConnectionPool,JdbcStore}`，阶段 3 落地 `jodoo.core.module.{ModuleManifest,ModuleState,ModuleInfo,ModuleGraph,ModuleSpec,ModuleManager,ModuleAdmin}`，阶段 4 落地 `jodoo.core.meta.{MetaModelDefs,MetaModelCodec,MetaModel,MetaModelMutations,MetaAdmin,ModelIntrospector}`；由于根包 `Expr/Domain/Values/Registry/Call/RpcServer` 尚未迁移，当前与 `orm` 存在过渡期双向引用，须在 `Expr/Domain/Values` 迁入 `expr`、`Call/Store/MemoryStore` 迁入 `runtime`、`Json/RpcServer` 迁入 `http` 后按下方依赖方向解除。

| 目标包 | 职责 | 归属类 |
| :--- | :--- | :--- |
| `jodoo.core.meta` | 元数据声明、继承解析、代际发布、元模型与只读自省 | `FieldType`、`FieldDef`、`ModelDef`、`Model`、`Constraint`、`Method`、`Registry`、`RegistryManager`、`MetaModelDefs`、`MetaModelCodec`、`MetaModel`、`MetaModelMutations`、`MetaAdmin`、`ModelIntrospector` |
| `jodoo.core.orm` | ORM 执行环境、查询与记录集、引用动作、外部标识 | `Env`、`Query`、`RecordSet`、`ReadGroup`、`OnDelete`、`XmlIds` |
| `jodoo.core.expr` | 表达式与查询求值 | `Expr`、`Domain`、`Values` |
| `jodoo.core.runtime` | 方法链、存储适配、连接池 | `Call`、`Store`、`MemoryStore`、`PoolConfig`、`PoolStats`、`PoolEntry`、`PooledConnection`、`ConnectionValidator`、`ConnectionPool`、`JdbcStore` |
| `jodoo.core.http` | JSON 编解码与传输适配 | `Json`、`RpcServer` |
| `jodoo.core.module` | 业务模块声明、依赖拓扑与生命周期 | `ModuleManifest`、`ModuleState`、`ModuleInfo`、`ModuleGraph`、`ModuleSpec`、`ModuleManager`、`ModuleMetaAdmin`、`ModuleAdmin` |
| `jodoo.core.ir` | Odoo IR 界面、动作与模块目录基础设施 | `IrDefs`、`IrModuleDefs`、`IrModuleService`、`ViewService`、`MenuService`、`ActionService`、`IrAdmin` |
| `jodoo.core.res` | Odoo base 伙伴/公司/用户/权限及参考数据 | `ResDefs`、`PartnerService`、`CompanyService`、`GroupService`、`UserService`、`ResAdmin` |

**依赖方向（单向，禁止包间环）**：

- `orm` 不依赖其他子包，仅通过根包 `Registry`/`Store`/`Expr`/`Domain`/`Values` 与 `Model.invoke` 契约执行；
- `meta` 过渡期仅因元模型行读写依赖 `orm.Env`；`runtime` 只依赖根包（过渡期，不依赖 `orm`/`expr`/`http`），`Call` 经 `Model.invoke` 参与方法链，`JdbcStore` 实现 `Store`，不触碰 `Env` 事务边界；
- `expr` 依赖 `meta` 与 `orm` 的只读 `Env` 契约，实现 `ComputeEvaluator`；
- `http` 依赖 `orm`、`runtime` 与 `meta` 的公共 API，不直接操作 `Store`；
- `module` 依赖 `meta`（模型声明与代际）、`orm`/`runtime`（`Env`/`Store` 初始化数据）与 `ir`（仅 `IrModuleDefs`/`IrModuleService` 目录投影契约，`ModuleMetaAdmin` 实现 `IrModuleService.Catalog`），`http` 仅通过 `ModuleAdmin`/`ModuleMetaAdmin` 调用模块生命周期，不直接操作模块目录；
- `ir` 依赖 `meta`（`MetaModelDefs` 与 `ir.model` 投影）、`orm`（`Env`/`XmlIds`）与根包声明，不依赖 `module`/`http`；根包仅通过 `IrDefs`/`IrModuleDefs` 声明、`IrAdmin`/`IrModuleService` 适配器接入；
- `res` 依赖根包声明与 `orm`（`Env`/`XmlIds`），不依赖 `module`/`http`/`ir` 的服务类；根包仅通过 `ResDefs` 声明与 `ResAdmin` 适配器接入；
- 当前 `Env.flush` 直接调用 `Expr.parse`、`MetaModel` 直接调用 `orm.Env` 属于阶段 0/4 遗留耦合，拆包时必须以 SPI 解除。

**准入规则**：

1. 单一职责：一个生产类只归属一个包；承担两个以上职责时，先拆协作者再加功能。
2. 包边界：`meta` 不持有 `Store`；`http` 所有写入经 `Env`；`Expr.Node` 只通过 `Env.read` 取值，不触碰存储实现。
3. 无可变全局状态：禁止 `public static` 可变字段；代际状态仅由 `RegistryManager` 的 `AtomicReference<Registry>` 持有。
4. 测试镜像分包：`test/jodoo/core/<subsystem>/` 与生产子包一一对应，一子系统一 `*Test.java`，`Fixtures` 仍为唯一 fixture 源；`run-tests.sh` 编译 `src` 下全部 `.java`，分包后无需修改入口。
5. 迁移门禁：每次迁移须 `./run-tests.sh` 全绿，且无任何跨包反向 import；未迁移存量类不得新增职责。

### 6.2 业务模块模块化（Odoo 模块化）

**核心与业务分离**：`jodoo.core` 只提供机制（Registry 组合、继承解析、代际演进、CRUD/事务、Expr/Domain、RPC）与 Odoo `base` 模块基础设施（`ir.model*`、`ir.ui.view`、`ir.ui.menu`、`ir.actions*`、`ir.module*` 以及 `res.*` 伙伴/公司/用户/权限/参考数据模型，均为 opt-in），**禁止在 `src/` 中硬编码任何业务模块模型**（如销售、采购、库存、制造）；`Fixtures` 中的 `sale.order`、`sale.order.line` 等仅为测试夹具，不得进入生产 core。业务能力以 Odoo 模块为单位外置为声明式贡献。

**一个业务模块的组成**（对应 Odoo `__manifest__.py` + `models/*.py`）：

- `module` 模块名与 `depends` 依赖列表（可为空）；
- 一组 `ModelDef` 贡献：具体模型（`_name`）、抽象 mixin（`abstractModel`）、原地扩展与附加 mixin（`_inherit`）、原型/多父混入继承、委托继承（`_inherits`）；
- 字段、方法层、约束、默认值与计算依赖声明；
- 可选的模块初始化数据（通过 `Env.create` 写入并纳入同一事务）。

**加载与边界规则**：

1. **拓扑加载**：按 `depends` 拓扑排序后依次登记 `ModelDef`；依赖缺失或成环在加载期拒绝；父模型及其扩展必须先于子模块登记（与 `_inherit` 语义一致）。
2. **单一入口**：跨模块交互只允许通过公开模型名、字段、方法与 `_inherit`/`_inherits` 契约；禁止直写其他模块的 `Store` 行，所有写入经 `Env` 并继承其 undo 事务。
3. **命名与冲突**：跨模块同名字段按 `mergeField` 单调合并，类型冲突即拒绝加载；自定义字段建议采用 `x_` 前缀降低命名碰撞。
4. **整模块原子发布**：`ModuleManager` 按 `depends` 拓扑顺序收集所有已安装模块的 `ModelDef`，通过 `RegistryManager.setModuleDefs` 一次性发布为一个新 `Registry` 代；依赖缺失/成环、组合失败或初始化数据失败均回滚到旧代，`generation` 不变（见 §3 第 10 条）。
5. **按需启用与停用**：`register` 仅登记不生效；`install`/`enable` 自动补齐依赖并写入 `data`；`uninstall`/`disable` 在存在已安装反向依赖时拒绝；`upgrade` 重发元数据并回填默认值；`installAuto` 安装全部 `auto_install` 模块。`/admin` 提供 `get_modules`、`register_module`、`update_module`、`install_module`、`enable_module`、`uninstall_module`、`disable_module`、`upgrade_module`、`install_auto`、`sync_ir_modules`。
6. **模块可测性**：每个业务模块自带测试，仅依赖最小内核 + 本模块 `ModelDef`，不依赖其他业务模块的具体记录；跨模块行为单列集成测试。
7. **校验归属**：`Env` 统一执行类型/必填/selection/关系/`REFERENCE` 目标/约束校验，业务模块只声明规则，不重复实现校验逻辑。
