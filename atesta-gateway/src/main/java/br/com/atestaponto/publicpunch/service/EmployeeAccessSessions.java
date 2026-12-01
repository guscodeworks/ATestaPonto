package br.com.atestaponto.publicpunch.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.params.SetParams;

/** Recuperacao Spring isolada: cookies e registros legados nunca concedem acesso. */
@Service
public class EmployeeAccessSessions {
    private static final long TTL = 900_000;
    private static final String CAS = """
            local current = redis.call('GET', KEYS[1])
            if current ~= ARGV[1] or redis.call('PTTL', KEYS[1]) <= 0 then return 0 end
            redis.call('SET', KEYS[1], ARGV[2], 'KEEPTTL')
            return 1
            """;
    private record Local(String value, long expires) {}
    public record Snapshot(String key, String raw, ObjectNode data) {
        @Override public String toString() { return "Session[redacted]"; }
    }
    private final ObjectProvider<JedisPooled> redis;
    private final ObjectMapper json;
    private final byte[] secret;
    private final String prefix;
    private final boolean secure, local;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Local> sessions = new ConcurrentHashMap<>();

    public EmployeeAccessSessions(ObjectProvider<JedisPooled> redis, ObjectMapper json, Environment env) {
        this.redis = redis; this.json = json;
        String value = env.getRequiredProperty("SESSION_SECRET").strip();
        if (value.length() < 32) throw new IllegalArgumentException("SESSION_SECRET invalido");
        secret = value.getBytes(StandardCharsets.UTF_8);
        secure = env.getProperty("NODE_ENV", "development").strip().equalsIgnoreCase("production");
        local = !secure && !env.getProperty("REDIS_ENABLED", Boolean.class, false);
        String namespace = env.getProperty("REDIS_NAMESPACE", secure ? "atestaponto:production" : "atestaponto:local").strip();
        if (namespace.length() > 128 || !namespace.matches("[A-Za-z0-9][A-Za-z0-9_-]*(?::[A-Za-z0-9][A-Za-z0-9_-]*)*"))
            throw new IllegalArgumentException("REDIS_NAMESPACE invalido");
        prefix = namespace + ":ponto:spring-session:";
    }

    /** Define o jti como a unica sessao do funcionario; o login anterior deixa de valer. */
    public String start(long employeeId, long ttlMs) {
        byte[] bytes = new byte[24]; random.nextBytes(bytes);
        String jti = EmployeeJwt.encode(bytes), key = prefix + "employee-current:" + employeeId;
        if (local) {
            synchronized (sessions) {
                sessions.values().removeIf(s -> s.expires() <= System.currentTimeMillis());
                sessions.put(key, new Local(jti, System.currentTimeMillis() + ttlMs));
            }
        } else client().set(key, jti, SetParams.setParams().px(ttlMs));
        return jti;
    }

    /** Fail-closed: jti ausente, diferente do atual ou Redis indisponivel recusa com 401. */
    public void requireCurrent(long employeeId, String jti) {
        String key = prefix + "employee-current:" + employeeId, current;
        try {
            if (local) {
                Local value = sessions.get(key);
                current = value == null || value.expires() <= System.currentTimeMillis() ? null : value.value();
            } else current = client().get(key);
        } catch (RuntimeException unavailable) { current = null; }
        if (jti == null || current == null || !MessageDigest.isEqual(
                jti.getBytes(StandardCharsets.UTF_8), current.getBytes(StandardCharsets.UTF_8)))
            throw new PublicPunchException(401, "SESSAO_ENCERRADA", "Sessao encerrada. Faca login novamente.");
    }

    public Snapshot recovery(HttpServletRequest request) {
        String sid = sid(request, "ATESTA_RECOVERY_SESSION");
        Snapshot stored = sid == null ? null : read(sid);
        if (stored == null || expired(stored.data()) || !stored.data().path("passwordRecovery").isObject()
                || stored.data().path("passwordRecovery").path("expiresAt").asLong(0) < System.currentTimeMillis())
            throw EmployeeJwt.denied("Código inválido ou expirado.");
        return stored;
    }

    public void createRecovery(HttpServletRequest request, HttpServletResponse response, ObjectNode recovery) {
        create(request, response, "ATESTA_RECOVERY_SESSION", "passwordRecovery", recovery);
    }

    private void create(HttpServletRequest request, HttpServletResponse response,
            String cookie, String attribute, ObjectNode context) {
        String previous = sid(request, cookie);
        if (previous != null) delete(key(previous));
        byte[] bytes = new byte[24]; random.nextBytes(bytes);
        String sid = EmployeeJwt.encode(bytes);
        var data = json.createObjectNode();
        data.putObject("cookie").put("expires", Instant.now().plusMillis(TTL).toString())
                .put("originalMaxAge", TTL).put("httpOnly", true).put("sameSite", "lax").put("secure", secure).put("path", "/");
        data.set(attribute, context);
        String serialized = data.toString();
        if (local) {
            synchronized (sessions) {
                sessions.values().removeIf(s -> s.expires() <= System.currentTimeMillis());
                if (sessions.size() >= 10000) throw new IllegalStateException("Armazenamento de recuperacao indisponivel");
                sessions.put(key(sid), new Local(serialized, System.currentTimeMillis() + TTL));
            }
        } else client().set(key(sid), serialized, SetParams.setParams().px(TTL));
        String signed = "s:" + sid + "." + signature(sid);
        response.addHeader("Set-Cookie", ResponseCookie.from(cookie, java.net.URLEncoder.encode(signed, StandardCharsets.UTF_8))
                .path("/").httpOnly(true).sameSite("Lax").secure(secure).maxAge(TTL / 1000).build().toString());
    }

    public boolean replace(Snapshot snapshot) {
        if (local) {
            synchronized (sessions) {
                Local current = sessions.get(snapshot.key());
                if (current == null || current.expires() <= System.currentTimeMillis() || !current.value().equals(snapshot.raw())) return false;
                sessions.put(snapshot.key(), new Local(snapshot.data().toString(), current.expires()));
                return true;
            }
        }
        return Long.valueOf(1).equals(client().eval(CAS, List.of(snapshot.key()), List.of(snapshot.raw(), snapshot.data().toString())));
    }

    private Snapshot read(String sid) {
        String key = key(sid), raw;
        if (local) {
            Local value = sessions.get(key);
            raw = value == null || value.expires() <= System.currentTimeMillis() ? null : value.value();
        } else raw = client().get(key);
        if (raw == null) return null;
        try {
            JsonNode data = json.readTree(raw);
            return data instanceof ObjectNode object ? new Snapshot(key, raw, object) : null;
        } catch (java.io.IOException e) { return null; }
    }
    private static boolean expired(ObjectNode data) {
        try { return !Instant.parse(data.path("cookie").path("expires").asText()).isAfter(Instant.now()); }
        catch (RuntimeException invalid) { return true; }
    }
    private String sid(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        for (var cookie : request.getCookies()) {
            if (!cookie.getName().equals(name)) continue;
            try {
                String value = java.net.URLDecoder.decode(cookie.getValue(), StandardCharsets.UTF_8);
                if (!value.startsWith("s:") || value.length() > 256) return null;
                int dot = value.lastIndexOf('.');
                String sid = value.substring(2, dot);
                if (!sid.matches("[A-Za-z0-9_-]{24,128}")) return null;
                if (MessageDigest.isEqual(signature(sid).getBytes(StandardCharsets.US_ASCII), value.substring(dot + 1).getBytes(StandardCharsets.US_ASCII))) return sid;
            } catch (RuntimeException invalid) { return null; }
        }
        return null;
    }
    private String signature(String sid) { return Base64.getEncoder().withoutPadding().encodeToString(EmployeeJwt.mac(secret, sid.getBytes(StandardCharsets.UTF_8), "HmacSHA256")); }
    private String key(String sid) { return prefix + HexFormat.of().formatHex(EmployeeJwt.sha256(sid.getBytes(StandardCharsets.UTF_8))); }
    private void delete(String key) { if (local) sessions.remove(key); else client().del(key); }
    private JedisPooled client() {
        JedisPooled client = redis.getIfAvailable();
        if (client == null) throw new IllegalStateException("Redis de sessao indisponivel");
        return client;
    }
}
