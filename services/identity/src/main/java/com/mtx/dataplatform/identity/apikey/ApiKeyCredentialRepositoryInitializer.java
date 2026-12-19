package com.mtx.dataplatform.identity.apikey;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * <pre>
 * 在属性绑定完成后构建凭证索引。
 * 用途：{@link ApiKeyCredentialRepository} 是 {@code @ConfigurationProperties} 绑定目标，
 *      不能在构造期依赖已绑定的列表，因此用独立的初始化器在容器就绪后建立索引。
 * </pre>
 */
@Component
class ApiKeyCredentialRepositoryInitializer {

    private final ApiKeyCredentialRepository repository;

    ApiKeyCredentialRepositoryInitializer(ApiKeyCredentialRepository repository) {
        this.repository = repository;
    }

    @PostConstruct
    void initialize() {
        repository.rebuild();
    }
}
