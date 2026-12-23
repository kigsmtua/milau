package io.github.kigsmtua.milau.storage.redis;

/** Every Lua script the provider runs; each is described at the top of its file in {@code lua/}. */
final class Scripts {

    static final LuaScript CREATE = LuaScript.load("create");
    static final LuaScript PUBLISH = LuaScript.load("publish");
    static final LuaScript UNSTAGE = LuaScript.load("unstage");
    static final LuaScript WRITE = LuaScript.load("write");
    static final LuaScript RESERVE = LuaScript.load("reserve");
    static final LuaScript PAGE = LuaScript.load("page");
    static final LuaScript EXPIRED = LuaScript.load("expired");
    static final LuaScript PURGE = LuaScript.load("purge");
    static final LuaScript APPEND_LOG = LuaScript.load("append-log");
    static final LuaScript READ_LOG = LuaScript.load("read-log");
    static final LuaScript SAVE_PROGRESS = LuaScript.load("save-progress");
    static final LuaScript HEARTBEAT = LuaScript.load("heartbeat");
    static final LuaScript SERVERS = LuaScript.load("servers");
    static final LuaScript REMOVE_SERVER = LuaScript.load("remove-server");
    static final LuaScript REMOVE_SILENT = LuaScript.load("remove-silent");
    static final LuaScript ACQUIRE_MASTER = LuaScript.load("acquire-master");
    static final LuaScript RELEASE_MASTER = LuaScript.load("release-master");
    static final LuaScript SAVE_RECURRING = LuaScript.load("save-recurring");
    static final LuaScript RECURRING_PAGE = LuaScript.load("recurring-page");
    static final LuaScript RECURRING_DUE = LuaScript.load("recurring-due");
    static final LuaScript SCHEDULE_RUNS = LuaScript.load("schedule-runs");
    static final LuaScript DELETE_RECURRING = LuaScript.load("delete-recurring");

    private Scripts() {
    }
}
