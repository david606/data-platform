package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.AdsMeituanOrderDailyMetricVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DimMeituanOrderStatusVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwdMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwsMeituanOrderStatusDailyVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanDeliveryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanMealVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanRefundVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.OdsFuiouOrderPushVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.OdsFuiouPaymentPushVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.DwdTaobaoShangouOrderHeaderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoOrderDetailQueryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoRefundFoodQueryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoShangouOrderVerificationPlugin;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * 测试用的 {@link DorisPhysicalOutputVerifier} 装配。
 *
 * <p><b>为什么放在测试代码里</b>：I-2 抽取后，业务专属插件位于 {@code manifest.meituan} 子包，
 * 平台主代码刻意<b>不再引用任何业务实现类名</b>——生产环境由容器自动发现全部插件。
 * 但既有测试需要「全部按表插件在场」的装配，因此把这份清单放在测试侧：
 * 测试本来就需要知道业务表，平台代码则不需要。</p>
 *
 * <p>清单顺序与抽取前 {@code DorisPhysicalOutputVerifier} 内 if/else 的分支顺序一致，
 * 便于逐条对照；注册表按表名索引，不依赖顺序。</p>
 */
public final class DorisVerifierTestFactory {

    private DorisVerifierTestFactory() {
    }

    /** 与生产装配等价的插件清单：平台通用 POC 表 + 业务专属表。 */
    public static List<PhysicalOutputVerifierPlugin> allPlugins(JdbcTemplate jdbcTemplate) {
        return List.of(
                new OdsOrderPocVerificationPlugin(jdbcTemplate),
                new OdsPaymentPocVerificationPlugin(jdbcTemplate),
                new OdsMeituanOrderVerificationPlugin(jdbcTemplate),
                new OdsMeituanRefundVerificationPlugin(jdbcTemplate),
                new OdsMeituanDeliveryVerificationPlugin(jdbcTemplate),
                new OdsMeituanMealVerificationPlugin(jdbcTemplate),
                new OdsTaobaoShangouOrderVerificationPlugin(jdbcTemplate),
                new OdsTaobaoOrderDetailQueryVerificationPlugin(jdbcTemplate),
                new OdsTaobaoRefundFoodQueryVerificationPlugin(jdbcTemplate),
                new DwdTaobaoShangouOrderHeaderVerificationPlugin(jdbcTemplate),
                new OdsFuiouOrderPushVerificationPlugin(jdbcTemplate),
                new OdsFuiouPaymentPushVerificationPlugin(jdbcTemplate),
                new DwdMeituanOrderVerificationPlugin(jdbcTemplate),
                new DimMeituanOrderStatusVerificationPlugin(jdbcTemplate),
                new DwsMeituanOrderStatusDailyVerificationPlugin(jdbcTemplate),
                new AdsMeituanOrderDailyMetricVerificationPlugin(jdbcTemplate));
    }

    public static DorisPhysicalOutputVerifier create(JdbcTemplate jdbcTemplate) {
        return new DorisPhysicalOutputVerifier(jdbcTemplate, allPlugins(jdbcTemplate));
    }

    /**
     * 与生产等价的插件注册表。
     *
     * <p>定位符白名单现在由注册表派生（已注册插件的表 + 旧版回退表），
     * 因此测试必须用同一份注册表取白名单，才能验证「注册即可解析」这一新语义。</p>
     */
    public static PhysicalOutputVerifierPluginRegistry registry(JdbcTemplate jdbcTemplate) {
        return new PhysicalOutputVerifierPluginRegistry(allPlugins(jdbcTemplate));
    }
}
