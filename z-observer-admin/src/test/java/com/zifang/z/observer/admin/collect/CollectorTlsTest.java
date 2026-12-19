package com.zifang.z.observer.admin.collect;

import com.zifang.z.observer.admin.security.SecretSource;
import com.zifang.z.observer.admin.store.LogStore;
import com.zifang.z.observer.admin.store.TraceStore;
import com.zifang.z.observer.core.protocol.CollectorAuth;
import com.zifang.z.observer.core.protocol.FrameCodec;
import com.zifang.z.observer.core.protocol.FrameHeader;
import com.zifang.z.observer.core.protocol.FrameType;
import io.netty.handler.ssl.SslContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 采集口 TLS / mTLS 端到端：证书库由 keytool 现生成。 */
class CollectorTlsTest {

    private static final String PASS = "changeit";
    private static final String SECRET = "tls-collector-token";

    @TempDir
    static Path dir;

    private static Path serverStore;
    private static Path clientStore;
    private static Path serverTrust;
    private static Path clientTrust;

    private CollectorServer server;
    private FrameDispatcher dispatcher;
    private LogStore logStore;

    @BeforeAll
    static void generateCerts() throws Exception {
        serverStore = dir.resolve("server.p12");
        clientStore = dir.resolve("client.p12");
        serverTrust = dir.resolve("server-trust.p12");
        clientTrust = dir.resolve("client-trust.p12");
        Path serverCert = dir.resolve("server.cer");
        Path clientCert = dir.resolve("client.cer");

        keytool("-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-storetype", "PKCS12", "-keystore", serverStore.toString(),
                "-storepass", PASS, "-keypass", PASS);
        keytool("-genkeypair", "-alias", "client", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=z-beat",
                "-storetype", "PKCS12", "-keystore", clientStore.toString(),
                "-storepass", PASS, "-keypass", PASS);
        keytool("-exportcert", "-rfc", "-alias", "server", "-keystore", serverStore.toString(),
                "-storepass", PASS, "-file", serverCert.toString());
        keytool("-exportcert", "-rfc", "-alias", "client", "-keystore", clientStore.toString(),
                "-storepass", PASS, "-file", clientCert.toString());
        keytool("-importcert", "-noprompt", "-alias", "server", "-file", serverCert.toString(),
                "-storetype", "PKCS12", "-keystore", clientTrust.toString(),
                "-storepass", PASS);
        keytool("-importcert", "-noprompt", "-alias", "client", "-file", clientCert.toString(),
                "-storetype", "PKCS12", "-keystore", serverTrust.toString(),
                "-storepass", PASS);
    }

    private static void keytool(String... args) throws Exception {
        Path keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool");
        if (!Files.isExecutable(keytool)) {
            keytool = Paths.get("keytool");
        }
        List<String> cmd = new ArrayList<String>();
        cmd.add(keytool.toString());
        for (String a : args) {
            cmd.add(a);
        }
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        int code = p.waitFor();
        if (code != 0) {
            throw new IllegalStateException("keytool 失败(" + code + "): " + out);
        }
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(SecretSource.COLLECTOR_KEYSTORE_PASSWORD_ENV);
        System.clearProperty(SecretSource.COLLECTOR_TRUSTSTORE_PASSWORD_ENV);
        if (server != null) {
            server.stop();
        }
    }

    private int start(boolean mtls) throws Exception {
        System.setProperty(SecretSource.COLLECTOR_KEYSTORE_PASSWORD_ENV, PASS);
        System.setProperty(SecretSource.COLLECTOR_TRUSTSTORE_PASSWORD_ENV, PASS);
        CollectorTlsProperties props = new CollectorTlsProperties();
        props.setEnabled(true);
        props.setKeystore(serverStore.toString());
        props.setTruststore(serverTrust.toString());
        props.setClientAuth(mtls);
        SslContext ssl = CollectorTlsSupport.build(props);
        logStore = new LogStore();
        dispatcher = new FrameDispatcher(logStore, new TraceStore(), new HeartbeatTracker());
        server = new CollectorServer(0, dispatcher, FrameHeader.MAX_BODY_LENGTH,
                SECRET.getBytes(StandardCharsets.UTF_8), ssl);
        return server.start();
    }

    private static SSLContext clientSsl(boolean withClientCert) throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(clientTrust)) {
            trust.load(in, PASS.toCharArray());
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        KeyManagerFactory kmf = null;
        if (withClientCert) {
            KeyStore key = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(clientStore)) {
                key.load(in, PASS.toCharArray());
            }
            kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(key, PASS.toCharArray());
        }
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf == null ? null : kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private static SSLSocket connectTls(int port, SSLContext ctx) throws Exception {
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
        s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        s.setSoTimeout(3000);
        s.startHandshake();
        return s;
    }

    private static void sendAuthAndLog(OutputStream out) throws IOException {
        out.write(FrameCodec.encode(FrameType.AUTH,
                CollectorAuth.buildAuthBody(SECRET.getBytes(StandardCharsets.UTF_8))));
        String body = "{\"instanceId\":\"i1\",\"events\":[{\"timestampMillis\":1000,"
                + "\"level\":\"ERROR\",\"message\":\"tls-ok\"}]}";
        out.write(FrameCodec.encode(FrameType.LOG_BATCH, body.getBytes(StandardCharsets.UTF_8)));
        out.flush();
    }

    @Test
    void mTLS下带客户端证书能投递日志() throws Exception {
        int port = start(true);
        try (SSLSocket s = connectTls(port, clientSsl(true))) {
            sendAuthAndLog(s.getOutputStream());
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && logStore.size() < 1) {
                Thread.sleep(20);
            }
        }
        assertThat(logStore.size()).isEqualTo(1);
        assertThat(dispatcher.rejectedCount()).isZero();
    }

    @Test
    void mTLS下不带客户端证书握手失败() throws Exception {
        int port = start(true);
        assertThatThrownBy(() -> {
            try (SSLSocket s = connectTls(port, clientSsl(false))) {
                sendAuthAndLog(s.getOutputStream());
                s.getInputStream().read();
            }
        }).isInstanceOf(IOException.class);
        Thread.sleep(200);
        assertThat(dispatcher.receivedCount()).isZero();
    }

    @Test
    void 明文客户端连不上启用了TLS的采集口() throws Exception {
        int port = start(false);
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(1000);
            sendAuthAndLog(s.getOutputStream());
            try {
                // TLS 服务端会把明文当坏握手，读回应触发断开或异常
                s.getInputStream().read();
            } catch (IOException ignored) {
                // 预期
            }
        }
        Thread.sleep(300);
        assertThat(dispatcher.receivedCount()).isZero();
    }

    @Test
    void 要素缺失时构建失败() {
        CollectorTlsProperties props = new CollectorTlsProperties();
        props.setEnabled(true);
        assertThatThrownBy(() -> CollectorTlsSupport.build(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keystore");
    }
}
