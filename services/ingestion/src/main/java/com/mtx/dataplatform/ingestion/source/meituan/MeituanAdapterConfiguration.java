package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 美团适配器的装配。
 *
 * <p>只声明一个 {@link MeituanEventMapper} Bean：适配器其余组件（Controller / Service /
 * Repository）都是 {@code @Component}/{@code @Service}/{@code @Repository}，由组件扫描装配。
 * 刻意不为 {@link MeituanSignatureVerifier} 声明 Bean——它需要密钥，必须在
 * {@link MeituanCallbackService} 内部按配置构造，避免把密钥做成可被任意注入的全局 Bean。</p>
 */
@Configuration
public class MeituanAdapterConfiguration {

    @Bean
    public MeituanEventMapper meituanEventMapper(ObjectMapper objectMapper) {
        return new MeituanEventMapper(objectMapper);
    }
}
