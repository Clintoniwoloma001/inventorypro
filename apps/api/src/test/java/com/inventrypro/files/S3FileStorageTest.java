package com.inventrypro.files;

import com.inventrypro.common.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.util.unit.DataSize;

import java.net.InetSocketAddress;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The bucket as a strict S3-compatible store sees it: plain bodies, path-style addresses. */
class S3FileStorageTest {
    @Test
    void storesPlainBytesAndStillFindsFilesFromBeforeTheBucket() throws Exception {
        Map<String, byte[]> bucket = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            String key = x.getRequestURI().getPath();
            byte[] body = x.getRequestBody().readAllBytes(), out = new byte[0];
            int status = 200;
            switch (x.getRequestMethod()) {
                case "PUT" -> {
                    if (x.getRequestHeaders().containsKey("x-amz-trailer")) status = 400;
                    else bucket.put(key, body);
                }
                case "GET" -> {
                    out = bucket.get(key);
                    if (out == null) {
                        status = 404;
                        out = "<Error><Code>NoSuchKey</Code><Message>gone</Message></Error>".getBytes();
                    }
                }
                default -> {
                    bucket.remove(key);
                    status = 204;
                }
            }
            x.sendResponseHeaders(status, status == 204 || out.length == 0 ? -1 : out.length);
            if (status != 204 && out.length > 0) x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        try {
            AppProperties props = mock(AppProperties.class);
            when(props.storage()).thenReturn(new AppProperties.Storage("s3", null, DataSize.ofMegabytes(8), new AppProperties.Storage.S3(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/storage/v1/s3", "eu-west-1", "files", "test", "test", true)));
            NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
            when(jdbc.queryForList(any(String.class), anyMap(), eq(byte[].class))).thenAnswer(i ->
                    ((Map<?, ?>) i.getArgument(1)).get("k").equals("tenants/1/letterhead/old.png") ? List.of("old".getBytes()) : List.of());
            S3FileStorage s3 = new S3FileStorage(props, jdbc);

            s3.put("tenants/1/letterhead/a.png", "picture".getBytes(), "image/png");
            assertThat(bucket).containsOnlyKeys("/storage/v1/s3/files/tenants/1/letterhead/a.png");
            assertThat(s3.get("tenants/1/letterhead/a.png")).isEqualTo("picture".getBytes());
            assertThat(s3.get("tenants/1/letterhead/old.png")).isEqualTo("old".getBytes());
            assertThatThrownBy(() -> s3.get("tenants/1/letterhead/none.png")).isInstanceOf(FileStorage.MissingFile.class);
            s3.delete("tenants/1/letterhead/a.png");
            assertThat((Collection<?>) bucket.values()).isEmpty();
        } finally {
            server.stop(0);
        }
    }
}
