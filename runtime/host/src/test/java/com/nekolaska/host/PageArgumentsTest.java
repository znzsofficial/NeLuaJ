package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.files.AppFiles;
import com.nekolaska.http.HttpOptions;
import com.nekolaska.http.HttpRequests;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class PageArgumentsTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();

    private static Object[] execute(String code, LuaTaskHost.Operations operations) throws Exception {
        var results = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var page = new LuaPage(1, 1, e -> fail(e.toString()), g -> {}, operations)) {
            page.launch("requests.lua", code, 5000, results::add);
            var result = results.poll(7, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
            return result.value;
        }
    }

    @Test public void requestFreezesNestedOptionsBeforeAwait() throws Exception {
        var snapshot = new AtomicReference<HttpOptions>();
        var result = execute("""
            local options={endpoint="api",method="POST",query={q="中文"},headers={Authorization="secret"},body="abc"}
            local pending=http.request(options)
            options.query.q="late"
            options.body="late"
            return __nl_await(pending)
            """, (key, args, reply) -> {
                snapshot.set((HttpOptions) args[0]);
                reply.success("ok", null, 200, 1);
                return null;
            });
        assertArrayEquals(new Object[]{"ok", null, 200L, 1L}, result);
        assertEquals("中文", snapshot.get().query().get("q"));
        assertEquals("abc", snapshot.get().body());
        assertFalse(snapshot.get().toString().contains("secret"));
    }

    @Test public void badOptionsNeverStartIo() throws Exception {
        try (var http = new HttpRequests(Map.of())) {
            assertArrayEquals(new Object[]{null,"arguments",0L,0L},
                    execute("return __nl_await(http.request({endpoint='api',url='untrusted'}))",
                            (key, args, reply) -> http.registerRequest(args, reply)));
        }
    }

    @Test public void binaryAndListingRoundTripInPage() throws Exception {
        try (var files = new AppFiles(dir.newFolder())) {
            assertArrayEquals(new Object[]{null,"encoding"}, execute(
                    "return __nl_await(appfile.write('invalid',string.char(255)))", files));
            var result = execute("""
                local data=string.char(0,255,128,1)
                assert(__nl_await(appfile.writeBytes("cache/a.bin",data)))
                local list=__nl_await(appfile.list("cache"))
                local bytes=__nl_await(appfile.readBytes("cache/a.bin"))
                local ok, reason=__nl_await(appfile.read("cache/a.bin"))
                local removed=__nl_await(appfile.delete("cache/a.bin"))
                return list[1], bytes==data, ok, reason, removed, __nl_await(appfile.exists("cache/a.bin"))
                """, files);
            assertArrayEquals(new Object[]{"a.bin",true,null,"encoding",true,false}, result);
        }
    }
}
