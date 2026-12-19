package com.zifang.z.observer.admin.collect;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 采集口 TLS / mTLS 配置（{@code z.observer.collector.tls.*}）。
 *
 * <p>证书库口令不进配置类：只从环境变量 / 系统属性取（见 {@code SecretSource}）。
 * 路径是部署资源位置，不是凭据，允许写在配置里。</p>
 */
@ConfigurationProperties(prefix = "z.observer.collector.tls")
public class CollectorTlsProperties {

    /** 是否启用 TLS。默认 false（兼容既有内网明文部署）。 */
    private boolean enabled = false;

    /** 服务端 PKCS12/JKS 证书库路径（含私钥与证书链）。 */
    private String keystore = "";

    /** 证书库类型。 */
    private String keystoreType = "PKCS12";

    /** 是否要求客户端证书（mTLS）。开启后必须配置 truststore。 */
    private boolean clientAuth = false;

    /** 信任客户端证书的证书库路径（mTLS 必填）。 */
    private String truststore = "";

    /** 信任库类型。 */
    private String truststoreType = "PKCS12";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getKeystore() {
        return keystore;
    }

    public void setKeystore(String keystore) {
        this.keystore = keystore;
    }

    public String getKeystoreType() {
        return keystoreType;
    }

    public void setKeystoreType(String keystoreType) {
        this.keystoreType = keystoreType;
    }

    public boolean isClientAuth() {
        return clientAuth;
    }

    public void setClientAuth(boolean clientAuth) {
        this.clientAuth = clientAuth;
    }

    public String getTruststore() {
        return truststore;
    }

    public void setTruststore(String truststore) {
        this.truststore = truststore;
    }

    public String getTruststoreType() {
        return truststoreType;
    }

    public void setTruststoreType(String truststoreType) {
        this.truststoreType = truststoreType;
    }
}
