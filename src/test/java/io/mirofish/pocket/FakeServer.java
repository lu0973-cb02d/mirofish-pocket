package io.mirofish.pocket;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * A scripted model endpoint on the loopback interface. The last reply repeats.
 * Hand-written because Android unit tests cannot compile against com.sun.net.httpserver.
 */
final class FakeServer implements AutoCloseable {
    static final class Reply {
        final int status;
        final String body;
        String retryAfter;
        long delay;
        Reply(int status, String body) { this.status = status; this.body = body; }
        Reply after(String value) { retryAfter = value; return this; }
        Reply slow(long ms) { delay = ms; return this; }
    }

    final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    final List<String> paths = Collections.synchronizedList(new ArrayList<>());
    private final ConcurrentLinkedDeque<Reply> replies = new ConcurrentLinkedDeque<>();
    private final ServerSocket server;

    FakeServer(Reply... script) throws IOException {
        Collections.addAll(replies, script);
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        daemon(() -> {
            while (!server.isClosed()) try {
                Socket socket = server.accept();
                daemon(() -> answer(socket));
            } catch (IOException closed) {
                return;
            }
        });
    }

    private static void daemon(Runnable task) {
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
    }

    static Reply ok(String content) { return finish(content, "stop"); }

    static Reply finish(String content, String reason) {
        return new Reply(200, "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"},\"finish_reason\":\"" + reason + "\"}]}");
    }

    String url() { return "http://127.0.0.1:" + server.getLocalPort() + "/v1/chat/completions"; }

    private static String line(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int c; (c = input.read()) != -1 && c != '\n'; ) if (c != '\r') line.write(c);
        return line.toString("UTF-8");
    }

    private void answer(Socket socket) {
        try (Socket s = socket) {
            InputStream input = new BufferedInputStream(s.getInputStream());
            String path = line(input).split(" ")[1];
            int length = 0;
            for (String header; !(header = line(input)).isEmpty(); )
                if (header.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
            byte[] request = new byte[length];
            for (int n = 0; n < length; ) n += input.read(request, n, length - n);
            bodies.add(new String(request, StandardCharsets.UTF_8));
            paths.add(path);
            Reply reply = replies.size() > 1 ? replies.poll() : replies.peek();
            Thread.sleep(reply.delay);
            byte[] data = reply.body.getBytes(StandardCharsets.UTF_8);
            OutputStream output = s.getOutputStream();
            output.write(("HTTP/1.1 " + reply.status + " X\r\nConnection: close\r\nContent-Length: " + data.length + "\r\n"
                    + (reply.retryAfter == null ? "" : "Retry-After: " + reply.retryAfter + "\r\n") + "\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            output.write(data);
            output.flush();
        } catch (IOException | InterruptedException clientWentAway) {
            // Expected when a test abandons a request.
        }
    }

    @Override public void close() throws IOException { server.close(); }
}
