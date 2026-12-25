package com.mtx.dataplatform.platformmanagement.publication.manifest;

/**
 * <pre>
 * 按表物理输出核验插件
 * 用途：把「某一张物理表如何核验」从平台分派代码中拆出，使新增一张表只需新增一个实现，
 *       而不必修改 DorisPhysicalOutputVerifier 的分派链。
 * 1. 每个实现只负责一张表，table() 返回该表在 Doris 物理定位符中的表名。
 * 2. 实现只做核验判定，不访问控制面数据库、不更新 Validation/Intent/Publication 状态、不执行发布。
 * 3. 实现必须对 Manifest 证据不全、结构不符、多行结果等情形返回明确分类的结果，不得默认放行。
 * 4. 平台分派器负责定位符解析、执行身份比对与 worker-output-v2 拒绝，插件不重复这些职责。
 * </pre>
 *
 * <p><b>这是既有 {@link PhysicalOutputVerifier} 端口之下的内部分派扩展点，不是第二套注册体系</b>：
 * 它复用本工程既有的「按标识查表 + 启动期唯一性校验 + 重复即失败」模式
 * （与 {@code WorkerExecutorRegistry}、{@code ValidationRuleRegistry}、{@code PhysicalReaderRegistry} 同构），
 * 不引入插件生命周期、动态类加载或独立配置文件。</p>
 */
public interface PhysicalOutputVerifierPlugin {

    /**
     * 本插件负责的物理表名，必须与 Doris 物理定位符中的表名逐字相等。
     */
    String table();

    /**
     * 核验一张表中的单个物理对象。
     *
     * @param request 已固定的执行身份、Manifest 身份及成员声明
     * @param locator 已解析且已通过执行身份比对的物理定位符
     * @return 明确分类的核验结果
     */
    PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator);
}
