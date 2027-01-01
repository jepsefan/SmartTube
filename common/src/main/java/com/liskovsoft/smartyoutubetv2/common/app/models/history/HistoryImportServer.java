package com.liskovsoft.smartyoutubetv2.common.app.models.history;

import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot, LAN-only HTTP endpoint, with a random URL capability and bounded raw uploads. */
public final class HistoryImportServer implements Closeable {
    private static final long TIMEOUT = 10 * 60 * 1000L;
    private static final long MAX_UPLOAD = 128L * 1024 * 1024;
    private final LocalHistoryRepository repository;
    private final LocalHistoryRepository.Scope scope;
    private final Listener listener;
    private final boolean export;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final String token;
    private volatile ServerSocket server;
    private volatile Socket client;
    private volatile long lastActivity = SystemClock.elapsedRealtime();
    public interface Listener {
        void ready(String url);
        void importing();
        void finished(LocalHistoryDatabase.ImportResult result);
        void failed();
        void exported(long count);
    }

    public HistoryImportServer(LocalHistoryRepository repository, Listener listener, boolean export) {
        this.export = export;
        this.repository = repository;
        this.scope = repository.currentScope();
        this.listener = listener;
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        StringBuilder builder = new StringBuilder();
        for (byte b : random) { int n = b & 255; builder.append(Character.forDigit(n >>> 4,16)).append(Character.forDigit(n & 15,16)); }
        token = builder.toString();
    }

    public void start() {
        new Thread(this::run, "HistoryImport").start();
        new Thread(() -> {
            try {
                while (!cancelled.get()) {
                    Thread.sleep(1000);
                    if (SystemClock.elapsedRealtime() - lastActivity >= TIMEOUT || !(export ? repository.isProfileCurrent(scope) : repository.isCurrent(scope))) {
                        close(); listener.failed(); return;
                    }
                }
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "HistoryImportTimeout").start();
    }

    private static Inet4Address lanAddress() throws IOException {
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface nic = interfaces.nextElement();
            String name = nic.getName().toLowerCase(Locale.ROOT);
            if (!nic.isUp() || nic.isLoopback() || name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") || name.startsWith("ppp")) continue;
            Enumeration<InetAddress> addresses = nic.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress address = addresses.nextElement();
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) return (Inet4Address)address;
            }
        }
        throw new IOException("No private LAN IPv4");
    }

    private void run() {
        try {
            Inet4Address address = lanAddress();
            try (ServerSocket socket = new ServerSocket()) {
                server = socket;
                if (cancelled.get()) return;
                socket.bind(new InetSocketAddress(address, 0), 4);
                socket.setSoTimeout(1000);
                String origin = "http://" + address.getHostAddress() + ":" + socket.getLocalPort();
                listener.ready(origin + "/" + token);
                while (!cancelled.get()) {
                    try (Socket connection = socket.accept()) {
                        client = connection;
                        if (cancelled.get()) return;
                        connection.setSoTimeout(15000);
                        if (!connection.getInetAddress().isSiteLocalAddress()) continue;
                        if (handle(connection, origin)) return;
                    } catch (SocketTimeoutException ignored) {
                        // accept or idle connection timeout
                    } catch (IOException ignored) {
                        // Invalid request or disconnected browser; allow retry.
                    } finally { client = null; }
                }
            }
        } catch (Exception error) {
            if (!cancelled.get()) listener.failed();
        } finally { close(); }
    }

    private boolean handle(Socket socket, String origin) throws IOException {
        InputStream input = new BufferedInputStream(socket.getInputStream());
        OutputStream output = socket.getOutputStream();
        String line = line(input, 4096);
        if (line == null) return false;
        String[] parts = line.split(" ");
        if (parts.length != 3) { reply(output,400,"text/plain","Bad request"); return false; }
        Map<String,String> headers = new HashMap<>();
        int total = 0;
        while ((line = line(input,4096)) != null && !line.isEmpty()) {
            if ((total += line.length()) > 16384) throw new IOException("Header limit");
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IOException("Invalid header");
            String key = line.substring(0,colon).trim().toLowerCase(Locale.ROOT);
            if (headers.containsKey(key)) throw new IOException("Duplicate header");
            headers.put(key,line.substring(colon+1).trim());
        }
        if (!origin.substring(7).equals(headers.get("host"))) { reply(output,403,"text/plain","Forbidden"); return false; }
        String path = "/" + token;
        if ("GET".equals(parts[0]) && path.equals(parts[1])) {
            lastActivity = SystemClock.elapsedRealtime();
            reply(output,200,"text/html",export ? exportPage(path) : page(path)); return false;
        }
        if (export) {
            if (!"GET".equals(parts[0]) || !(path + "/download").equals(parts[1]) || !repository.isProfileCurrent(scope)) {
                reply(output,403,"text/plain","Forbidden"); return false;
            }
            lastActivity = SystemClock.elapsedRealtime();
            listener.importing();
            try {
                String stamp = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Disposition: attachment; filename=\"smarttube-history-" + stamp + ".json\"\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n\r\n").getBytes("US-ASCII"));
                long count = repository.exportHistory(scope, new FilterOutputStream(output) {
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        out.write(b,off,len); lastActivity = SystemClock.elapsedRealtime();
                    }
                }, cancelled);
                output.flush();
                listener.exported(count);
            } catch (Exception error) { if (!cancelled.get()) listener.failed(); }
            return true;
        }
        if (!"POST".equals(parts[0]) || !parts[1].startsWith(path + "/") ||
                !origin.equals(headers.get("origin")) || !"application/octet-stream".equals(headers.get("content-type")) ||
                headers.containsKey("transfer-encoding")) {
            reply(output,403,"text/plain","Forbidden"); return false;
        }
        String format = parts[1].substring(path.length()+1);
        if (!Arrays.asList("json","html","zip").contains(format)) { reply(output,400,"text/plain","Unsupported file"); return false; }
        long size;
        try { size = Long.parseLong(headers.get("content-length")); }
        catch (Exception error) { reply(output,411,"text/plain","Length required"); return false; }
        if (size <= 0 || size > MAX_UPLOAD) { reply(output,413,"text/plain","File too large (128 MiB limit)"); return false; }
        lastActivity = SystemClock.elapsedRealtime();
        listener.importing();
        try {
            LocalHistoryDatabase.ImportResult result = repository.importTakeout(scope, new Upload(input,size),format,cancelled);
            listener.finished(result);
            reply(output,200,"application/json","{\"added\":"+result.added+",\"existing\":"+result.existing+",\"invalid\":"+result.invalid+",\"total\":"+result.total+"}");
        } catch (Exception error) {
            if (!cancelled.get()) { listener.failed(); reply(output,400,"text/plain","Import failed. Check file and profile."); }
        }
        return true;
    }

    private final class Upload extends InputStream {
        private final InputStream input;
        private long remaining;
        Upload(InputStream input,long remaining) { this.input=input; this.remaining=remaining; }
        @Override public int read() throws IOException {
            byte[] one=new byte[1]; return read(one,0,1)<0 ? -1 : one[0]&255;
        }
        @Override public int read(byte[] b,int offset,int length) throws IOException {
            if (cancelled.get()) throw new IOException("Cancelled");
            if (length==0) return 0;
            if (remaining==0) return -1;
            int n=input.read(b,offset,(int)Math.min(remaining,length));
            if (n<0) throw new EOFException("Incomplete upload");
            remaining-=n; lastActivity=SystemClock.elapsedRealtime(); return n;
        }
    }

    private static String line(InputStream input,int limit) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int n;
        while ((n=input.read())!=-1) {
            if (n=='\n') return bytes.toString("US-ASCII");
            if (n!='\r') bytes.write(n);
            if (bytes.size()>limit) throw new IOException("Line limit");
        }
        return null;
    }

    private static void reply(OutputStream output,int status,String type,String body) throws IOException {
        byte[] data=body.getBytes("UTF-8");
        String headers="HTTP/1.1 "+status+(status==200?" OK":" Error")+"\r\nContent-Type: "+type+"; charset=utf-8\r\nContent-Length: "+data.length+
                "\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"+
                "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'\r\n\r\n";
        output.write(headers.getBytes("US-ASCII")); output.write(data); output.flush();
    }

    private static String exportPage(String path) {
        return "<!doctype html><html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"+
            "<title>SmartTube History</title><style>body{font:18px system-ui;max-width:520px;margin:40px auto;padding:16px;background:#151515;color:white}a{display:inline-block;padding:14px;background:#2196f3;color:white;border-radius:8px;text-decoration:none}</style>"+
            "<h1>SmartTube History</h1><p id=hint>Download your local history backup.</p><a id=b href='"+path+"/download' download>Download JSON</a>"+
            "<script>if(navigator.language.startsWith('sv')){document.getElementById('hint').textContent='Ladda ner en säkerhetskopia av din lokala historik.';document.getElementById('b').textContent='Ladda ner JSON';}</script></html>";
    }

    private static String page(String path) {
        return "<!doctype html><html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"+
            "<title>SmartTube History</title><style>body{font:18px system-ui;max-width:520px;margin:40px auto;padding:16px;background:#151515;color:white}button,input{font:inherit;margin:16px 0;max-width:100%}button{padding:12px;background:#2196f3;color:white;border:0;border-radius:8px}pre{white-space:pre-wrap}</style>"+
            "<h1>SmartTube History</h1><p id=hint>Choose your Google Takeout watch history.</p><input id=f type=file accept='.json,.html,.zip'><br><button id=b>Import</button><pre id=s></pre>"+
            "<script>const sv=navigator.language.startsWith('sv'),f=document.getElementById('f'),b=document.getElementById('b'),s=document.getElementById('s');if(sv){document.getElementById('hint').textContent='Välj din visningshistorik från Google Takeout.';b.textContent='Importera';}"+
            "b.onclick=async()=>{const file=f.files[0];if(!file)return;const ext=file.name.split('.').pop().toLowerCase();if(!['json','html','zip'].includes(ext)){s.textContent=sv?'Fel filtyp':'Unsupported file';return;}b.disabled=true;s.textContent=sv?'Importerar…':'Importing…';try{const r=await fetch('"+path+"/'+ext,{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:file});if(!r.ok)throw Error();const x=await r.json();s.textContent=(sv?'Nya: ':'New: ')+x.added+'\\n'+(sv?'Redan sparade: ':'Already saved: ')+x.existing+'\\n'+(sv?'Ogiltiga: ':'Invalid: ')+x.invalid+'\\n'+(sv?'Totalt: ':'Total: ')+x.total;}catch(e){s.textContent=sv?'Importen misslyckades. Starta en ny import på TV:n.':'Import failed. Start a new import on the TV.';}};</script></html>";
    }

    @Override public void close() {
        cancelled.set(true);
        try { if (server!=null) server.close(); } catch(IOException ignored) {}
        try { if (client!=null) client.close(); } catch(IOException ignored) {}
    }
}
