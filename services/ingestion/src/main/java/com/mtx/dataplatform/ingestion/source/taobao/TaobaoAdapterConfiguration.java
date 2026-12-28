package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 淘宝闪购适配器装配。
 *
 * <p>验签器需要密钥，由 {@link TaobaoCallbackService} 内部按配置构造，不做成全局 Bean。</p>
 */
@Configuration
public class TaobaoAdapterConfiguration {

    @Bean
    public TaobaoCallbackParser taobaoCallbackParser(ObjectMapper objectMapper) {
        return new TaobaoCallbackParser(objectMapper);
    }

    @Bean
    public TaobaoEventMapper taobaoEventMapper(ObjectMapper objectMapper) {
        return new TaobaoEventMapper(objectMapper);
    }
}
