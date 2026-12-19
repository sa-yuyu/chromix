// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.HttpStatusCarrier;
import io.github.chromix.adblock.AdBlockLists.Document;
import io.github.chromix.adblock.AdBlockLists.IncludePlanner;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.*;

/** Fetches one document. Only the caller can accept it into a subscription. */
final class SubscriptionDownload {
    static final int LIST_BYTES = 32 * 1024 * 1024;
    private final OkHttpClient http;

    SubscriptionDownload(OkHttpClient http) { this.http = http; }

    private static final class SubscriptionHttpError extends java.io.IOException implements HttpStatusCarrier {
        private final int status;
        SubscriptionHttpError(int status) {
            super("订阅 HTTP " + status);
            this.status = status;
        }
        @Override public int httpStatus() { return status; }
    }

    static void checkDownloadSize(long bytes) throws java.io.IOException {
        if (bytes > LIST_BYTES) throw new java.io.IOException("单个订阅超过 " + (LIST_BYTES / (1024 * 1024)) + " MiB");
    }

    Document download(String address, Document previous, BooleanSupplier current, IncludePlanner include,
                      SubscriptionBudget.Reservation budget) throws Exception {
        HttpUrl url = HttpUrl.get(address);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (url.username().length() != 0 || url.password().length() != 0) throw new IllegalArgumentException("订阅网址不能包含账号密码");
            if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
            Request.Builder request = new Request.Builder().url(url).header("Accept", "text/plain");
            boolean conditional = previous != null && url.toString().equals(previous.finalUrl())
                    && (previous.etag() != null || previous.modified() != null);
            if (conditional) {
                String etag = previous.etag(), modified = previous.modified();
                if (etag != null) request.header("If-None-Match", etag);
                if (modified != null) request.header("If-Modified-Since", modified);
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new java.io.IOException("订阅下载超时");
            Call call = http.newCall(request.build()); call.timeout().timeout(remaining, TimeUnit.NANOSECONDS);
            if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                call.cancel();
                throw new CancellationException();
            }
            try (Response response = call.execute()) {
                if (response.code() == 304 && conditional)
                    return previous.checked(response.header("ETag"), response.header("Last-Modified"));
                if (response.code() >= 300 && response.code() <= 399) {
                    String location = response.header("Location");
                    HttpUrl next = location == null ? null : url.resolve(location);
                    if (redirects == 5 || next == null || url.isHttps() && !next.isHttps()) throw new java.io.IOException("订阅重定向无效");
                    if (include != null) {
                        synchronized (include) { include.redirect(address, next.toString()); }
                    }
                    url = next;
                    continue;
                }
                ResponseBody body = response.body();
                if (response.code() != 200) throw new SubscriptionHttpError(response.code());
                if (body == null) throw new java.io.IOException("订阅响应体为空");
                String type = response.header("Content-Type", "").toLowerCase(Locale.ROOT);
                if (type.contains("text/html") || type.contains("application/xhtml")) throw new java.io.IOException("订阅不是规则文本");
                checkDownloadSize(body.contentLength());
                if (body.contentLength() > 0) budget.resize((int) body.contentLength());
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream input = body.byteStream()) {
                    byte[] buffer = new byte[16384]; int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) { call.cancel(); throw new CancellationException(); }
                        checkDownloadSize(out.size() + count);
                        if (out.size() + count > body.contentLength()) budget.resize(out.size() + count);
                        out.write(buffer, 0, count);
                    }
                }
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
                int bodyBytes = out.size();
                if (text.startsWith("\ufeff")) {
                    text = text.substring(1);
                    bodyBytes -= 3;
                }
                int first = 0;
                while (first < text.length() && text.charAt(first) <= ' ') first++;
                if (first == text.length() || text.charAt(first) == '<') throw new java.io.IOException("订阅返回了空文本或网页");
                String finalUrl = url.toString();
                String etag = response.header("ETag");
                String modified = response.header("Last-Modified");
                return Document.received(address, finalUrl, text, bodyBytes, etag, modified, previous);
            } catch (Exception failure) {
                if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                throw failure;
            }
        }
        throw new java.io.IOException("订阅重定向过多");
    }
}
