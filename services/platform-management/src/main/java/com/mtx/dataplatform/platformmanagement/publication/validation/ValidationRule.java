package com.mtx.dataplatform.platformmanagement.publication.validation;

/**
 * 单条数据质量规则的扩展点。
 *
 * <p>规则实现只接收不可变执行上下文并返回结果，不应访问发布控制 Repository、
 * 修改 Write Intent 或操作 Published Pointer。规则实现应保持无副作用，或自行保证重复执行安全。</p>
 */
public interface ValidationRule {

    String ruleId();

    String ruleVersion();

    ValidationRuleResult evaluate(ValidationRuleContext context);
}
