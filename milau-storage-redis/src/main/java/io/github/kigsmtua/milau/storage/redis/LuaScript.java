package io.github.kigsmtua.milau.storage.redis;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import redis.clients.jedis.UnifiedJedis;
import redis.clients.jedis.exceptions.JedisNoScriptException;

/**
 * One of the Lua scripts in {@code lua/}, with {@code common.lua} in front of it. A script runs with
 * {@code EVALSHA}; when Redis does not have it cached, as after a restart, it runs once with
 * {@code EVAL}, which caches it again.
 */
final class LuaScript {

    private static final String COMMON = read("common");

    private final String name;
    private final String source;
    private final String sha;

    private LuaScript(String name, String source) {
        this.name = name;
        this.source = source;
        this.sha = sha1(source);
    }

    /** Loads {@code lua/<name>.lua} from the classpath. */
    static LuaScript load(String name) {
        return new LuaScript(name, COMMON + "\n-- " + name + ".lua\n" + read(name));
    }

    String name() {
        return name;
    }

    /**
     * Runs the script.
     *
     * @param redis the client
     * @param keys the keys the script declares
     * @param args the arguments, the key prefix first
     * @return the script's reply: a String, Long, null or List of these
     */
    Object run(UnifiedJedis redis, List<String> keys, List<String> args) {
        try {
            return redis.evalsha(sha, keys, args);
        } catch (JedisNoScriptException e) {
            return redis.eval(source, keys, args);
        }
    }

    private static String read(String name) {
        String resource = "lua/" + name + ".lua";
        try (InputStream in = LuaScript.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + resource, e);
        }
    }

    private static String sha1(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is part of every Java platform", e);
        }
    }
}
