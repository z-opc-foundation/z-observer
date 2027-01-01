package com.zifang.z.observer.admin.collect;

import com.zifang.util.core.lang.StringUtil;
import com.zifang.util.core.net.TlsUtil;
import com.zifang.z.observer.admin.security.SecretSource;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;

/** 由证书库构建采集口 Netty SslContext；口令只从环境变量 / 系统属性读取。 */
public final class CollectorTlsSupport {

    private CollectorTlsSupport() {
    }

    public static SslContext build(CollectorTlsProperties props) {
        if (props == null || !props.isEnabled()) {
            return null;
        }
        String keystorePath = StringUtil.trimToEmpty(props.getKeystore());
        if (keystorePath.isEmpty()) {
            throw new IllegalStateException(
                    "采集口 TLS 已启用但 z.observer.collector.tls.keystore 为空");
        }
        char[] keystorePassword = password(SecretSource.COLLECTOR_KEYSTORE_PASSWORD_ENV);
        if (keystorePassword == null) {
            throw new IllegalStateException(
                    "采集口 TLS 已启用但没配证书库口令：环境变量 "
                            + SecretSource.COLLECTOR_KEYSTORE_PASSWORD_ENV + " 必须有值");
        }
        try {
            KeyManagerFactory kmf = TlsUtil.keyManagers(keystorePath, props.getKeystoreType(),
                    keystorePassword);
            SslContextBuilder builder = SslContextBuilder.forServer(kmf);
            if (props.isClientAuth()) {
                String truststorePath = StringUtil.trimToEmpty(props.getTruststore());
                if (truststorePath.isEmpty()) {
                    throw new IllegalStateException(
                            "采集口 mTLS 已启用但 z.observer.collector.tls.truststore 为空");
                }
                char[] trustPassword = password(SecretSource.COLLECTOR_TRUSTSTORE_PASSWORD_ENV);
                if (trustPassword == null) {
                    throw new IllegalStateException(
                            "采集口 mTLS 已启用但没配信任库口令：环境变量 "
                                    + SecretSource.COLLECTOR_TRUSTSTORE_PASSWORD_ENV + " 必须有值");
                }
                TrustManagerFactory tmf = TlsUtil.trustManagers(truststorePath,
                        props.getTruststoreType(), trustPassword);
                builder.trustManager(tmf).clientAuth(ClientAuth.REQUIRE);
            }
            return builder.build();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("采集口 TLS 初始化失败: " + e.getMessage(), e);
        }
    }

    private static char[] password(String envName) {
        String v = SecretSource.fromEnv(envName);
        return v == null ? null : v.toCharArray();
    }
}
