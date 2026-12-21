package com.ecam.gc100;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ThumbnailUtils;
import android.provider.MediaStore;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Zero-dependency embedded HTTP Live Tether & Batch ZIP Server for Android 4.1.2 (API 16) (v10.0):
 *   GET /                         -> Sleek Leica/Fuji dark Live Tether web app (auto-refresh, ★ filter, batch .zip)
 *   GET /api/list                 -> Live JSON photo/video manifest (name, size, mtime, vid, star)
 *   GET /api/star?file=<fn>       -> Toggle ★ favorite synced directly with PlaybackActivity
 *   GET /api/zip?mode=favs        -> Streaming zero-compression (STORED) .zip of all ★ favorites (32KB RAM!)
 *   GET /api/zip?files=a.jpg,...  -> Streaming zero-compression (STORED) .zip of selected files
 *   GET /thumb/<fn>               -> Instant .thumbs/ sidecar JPEG (falls back to on-the-fly decode)
 *   GET /photo/<fn>               -> Full-resolution original JPEG/MP4 (inline or ?dl=1 attachment)
 */
public class WifiPhotoServer {

    private static final String TAG = "GC100Drop";
    private static final String FAV_PREFS = "ecam_playback_favs";

    private final Context appCtx;
    private final File photoDir;
    private final int port;
    private ServerSocket serverSocket;
    private volatile boolean running = false;

    public WifiPhotoServer(File photoDir, int port) {
        this(null, photoDir, port);
    }

    public WifiPhotoServer(Context ctx, File photoDir, int port) {
        this.appCtx = (ctx != null) ? ctx.getApplicationContext() : null;
        this.photoDir = photoDir;
        this.port = port;
    }

    public boolean start() {
        if (running) return true;
        try {
            serverSocket = new ServerSocket(port);
            running = true;
            new Thread(new Runnable() {
                @Override
                public void run() { acceptLoop(); }
            }, "WifiPhotoDrop").start();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "start failed", t);
            return false;
        }
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Throwable ignored) {}
            serverSocket = null;
        }
    }

    public boolean isRunning() { return running; }

    private void acceptLoop() {
        while (running && serverSocket != null) {
            try {
                final Socket sock = serverSocket.accept();
                new Thread(new Runnable() {
                    @Override public void run() { handleClient(sock); }
                }).start();
            } catch (Throwable ignored) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream()));
            OutputStream out = new BufferedOutputStream(sock.getOutputStream(), 32768);
            String reqLine = in.readLine();
            if (reqLine == null) return;
            String[] parts = reqLine.split(" ");
            String rawTarget = (parts.length >= 2) ? parts[1] : "/";
            int qIdx = rawTarget.indexOf('?');
            String path = (qIdx >= 0) ? rawTarget.substring(0, qIdx) : rawTarget;
            String query = (qIdx >= 0) ? rawTarget.substring(qIdx + 1) : "";

            if ("/".equals(path) || "/index.html".equals(path)) {
                byte[] html = buildWebAppHtml().getBytes("UTF-8");
                writeHeader(out, 200, "text/html; charset=utf-8", html.length, null, "no-store");
                out.write(html);
            } else if ("/api/list".equals(path)) {
                byte[] json = buildListJson().getBytes("UTF-8");
                writeHeader(out, 200, "application/json; charset=utf-8", json.length, null, "no-store");
                out.write(json);
            } else if ("/api/star".equals(path)) {
                String fn = safeName(queryParam(query, "file"));
                boolean nowStar = toggleStarRemote(fn);
                byte[] json = ("{\"file\":\"" + escJson(fn) + "\",\"star\":" + nowStar + "}").getBytes("UTF-8");
                writeHeader(out, 200, "application/json; charset=utf-8", json.length, null, "no-store");
                out.write(json);
            } else if ("/api/zip".equals(path)) {
                handleZipDownload(out, query);
            } else if (path.startsWith("/thumb/")) {
                String name = safeName(path.substring(7));
                File f = new File(photoDir, name);
                if (f.exists() && f.isFile()) {
                    File tf = ImageProcessor.getThumbCacheFile(f);
                    if (tf != null && tf.exists() && tf.length() > 512) {
                        writeHeader(out, 200, "image/jpeg", tf.length(), null, "public, max-age=3600");
                        streamFile(tf, out);
                    } else {
                        byte[] thumb = makeThumbJpeg(f);
                        writeHeader(out, 200, "image/jpeg", thumb.length, null, "public, max-age=3600");
                        out.write(thumb);
                    }
                } else {
                    write404(out);
                }
            } else if (path.startsWith("/photo/")) {
                String name = safeName(path.substring(7));
                File f = new File(photoDir, name);
                if (f.exists() && f.isFile()) {
                    String ct = name.toLowerCase(Locale.US).endsWith(".mp4") ? "video/mp4" : "image/jpeg";
                    String disp = "1".equals(queryParam(query, "dl"))
                            ? ("attachment; filename=\"" + name + "\"") : null;
                    writeHeader(out, 200, ct, f.length(), disp, "public, max-age=300");
                    streamFile(f, out);
                } else {
                    write404(out);
                }
            } else {
                write404(out);
            }
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    private void handleZipDownload(OutputStream out, String query) throws Exception {
        String mode = queryParam(query, "mode");
        String filesParam = queryParam(query, "files");
        List<File> targets = new ArrayList<File>();
        String zipName = "GC100_ECam_Photos.zip";

        if ("favs".equals(mode)) {
            zipName = "GC100_ECam_Favorites.zip";
            Set<String> favs = loadFavorites();
            for (File f : listMediaFiles()) {
                if (favs.contains(f.getName())) targets.add(f);
            }
        } else if (filesParam != null && filesParam.length() > 0) {
            zipName = "GC100_ECam_Selected.zip";
            String[] names = filesParam.split(",");
            for (String raw : names) {
                String n = safeName(raw);
                if (n.length() == 0) continue;
                File f = new File(photoDir, n);
                if (f.exists() && f.isFile()) targets.add(f);
            }
        } else {
            targets.addAll(listMediaFiles());
        }

        if (targets.isEmpty()) {
            byte[] msg = "No matching files to zip".getBytes("UTF-8");
            writeHeader(out, 404, "text/plain; charset=utf-8", msg.length, null, "no-store");
            out.write(msg);
            return;
        }

        // Stream directly over socket with Connection: close (zero RAM buffering, STORED mode!)
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: application/zip\r\n");
        h.append("Content-Disposition: attachment; filename=\"").append(zipName).append("\"\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("ASCII"));

        ZipOutputStream zos = new ZipOutputStream(out);
        byte[] buf = new byte[32768];
        CRC32 crc = new CRC32();
        for (File f : targets) {
            long size = f.length();
            crc.reset();
            FileInputStream cfis = new FileInputStream(f);
            try {
                int n;
                while ((n = cfis.read(buf)) > 0) crc.update(buf, 0, n);
            } finally {
                cfis.close();
            }
            ZipEntry ze = new ZipEntry(f.getName());
            ze.setMethod(ZipEntry.STORED);
            ze.setSize(size);
            ze.setCompressedSize(size);
            ze.setCrc(crc.getValue());
            ze.setTime(f.lastModified());
            zos.putNextEntry(ze);
            FileInputStream fis = new FileInputStream(f);
            try {
                int n;
                while ((n = fis.read(buf)) > 0) zos.write(buf, 0, n);
            } finally {
                fis.close();
            }
            zos.closeEntry();
        }
        zos.finish();
        zos.flush();
    }

    private List<File> listMediaFiles() {
        List<File> res = new ArrayList<File>();
        File[] list = (photoDir != null) ? photoDir.listFiles() : null;
        if (list == null) return res;
        Arrays.sort(list, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                int c = Long.valueOf(b.lastModified()).compareTo(a.lastModified());
                return (c != 0) ? c : b.getName().compareTo(a.getName());
            }
        });
        for (File f : list) {
            if (!f.isFile()) continue;
            String lo = f.getName().toLowerCase(Locale.US);
            if (lo.endsWith(".jpg") || lo.endsWith(".mp4")) res.add(f);
        }
        return res;
    }

    private Set<String> loadFavorites() {
        Set<String> out = new HashSet<String>();
        if (appCtx == null) return out;
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE);
            Set<String> s = sp.getStringSet("stars", null);
            if (s != null) out.addAll(s);
        } catch (Throwable ignored) {}
        return out;
    }

    private synchronized boolean toggleStarRemote(String name) {
        if (appCtx == null || name == null || name.length() == 0) return false;
        Set<String> favs = loadFavorites();
        boolean nowStar;
        if (favs.contains(name)) {
            favs.remove(name);
            nowStar = false;
        } else {
            favs.add(name);
            nowStar = true;
        }
        appCtx.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet("stars", new HashSet<String>(favs)).apply();
        return nowStar;
    }

    private String buildListJson() {
        List<File> files = listMediaFiles();
        Set<String> favs = loadFavorites();
        StringBuilder sb = new StringBuilder(files.size() * 96 + 16);
        sb.append('[');
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            String n = f.getName();
            boolean isVid = n.toLowerCase(Locale.US).endsWith(".mp4");
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"").append(escJson(n))
              .append("\",\"size\":").append(f.length())
              .append(",\"mtime\":").append(f.lastModified())
              .append(",\"vid\":").append(isVid)
              .append(",\"star\":").append(favs.contains(n))
              .append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    private static String escJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.length() == 0) return "";
        String[] pairs = query.split("&");
        for (String p : pairs) {
            int eq = p.indexOf('=');
            if (eq > 0 && key.equals(p.substring(0, eq))) {
                try { return URLDecoder.decode(p.substring(eq + 1), "UTF-8"); }
                catch (Throwable ignored) { return p.substring(eq + 1); }
            }
        }
        return "";
    }

    private String safeName(String raw) {
        if (raw == null) return "";
        try { raw = URLDecoder.decode(raw, "UTF-8"); } catch (Throwable ignored) {}
        int q = raw.indexOf('?');
        if (q >= 0) raw = raw.substring(0, q);
        return new File(raw).getName(); // prevents path traversal
    }

    private void streamFile(File f, OutputStream out) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            fis.close();
        }
    }

    private byte[] makeThumbJpeg(File f) {
        try {
            Bitmap b;
            if (f.getName().toLowerCase(Locale.US).endsWith(".mp4")) {
                b = ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
            } else {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 8;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            }
            if (b != null) {
                ImageProcessor.saveThumbPreviewFromBitmap(f, b);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 78, baos);
                b.recycle();
                return baos.toByteArray();
            }
        } catch (Throwable ignored) {}
        return new byte[0];
    }

    private String buildWebAppHtml() {
        return "<!doctype html><html lang=en><head><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<title>GC100 E-Cam Live Tether</title><style>"
            + ":root{--bg:#0b0d11;--card:#151921;--line:#262d3a;--amber:#ff6d00;--mint:#69f0ae;--gold:#ffd54f;--txt:#eef2f7;--mut:#8c99a8}"
            + "*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--txt);font-family:system-ui,-apple-system,sans-serif;padding:14px 14px 48px}"
            + ".top{display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between;margin-bottom:12px}"
            + ".brand{display:flex;align-items:center;gap:10px}h1{margin:0;font-size:19px;letter-spacing:.4px;color:var(--amber)}"
            + ".sub{font-size:12px;color:var(--mut);font-family:ui-monospace,monospace}"
            + ".bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-bottom:14px}"
            + "button,.btn{background:#1b212c;color:var(--txt);border:1px solid var(--line);border-radius:10px;padding:7px 12px;font-size:13px;font-weight:700;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center;gap:6px}"
            + "button.on{background:var(--amber);color:#000;border-color:var(--amber)}"
            + "button.mint{background:#10291e;color:var(--mint);border-color:#266b4c}"
            + "button.gold{background:#2d2411;color:var(--gold);border-color:#6b541b}"
            + ".dot{width:8px;height:8px;border-radius:50%;background:var(--mut)}.live .dot{background:var(--mint);box-shadow:0 0 8px var(--mint)}"
            + ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:10px}"
            + ".card{position:relative;background:var(--card);border-radius:12px;overflow:hidden;border:1px solid var(--line);transition:border-color .15s}"
            + ".card.sel{border-color:var(--mint);box-shadow:0 0 0 1px var(--mint)}"
            + ".thumbWrap{position:relative;aspect-ratio:4/3;background:#0e1117;cursor:pointer;overflow:hidden}"
            + ".thumbWrap img{width:100%;height:100%;object-fit:cover;display:block}"
            + ".badge{position:absolute;top:7px;left:7px;background:rgba(10,12,16,.82);color:#fff;font-size:11px;font-weight:700;padding:3px 7px;border-radius:6px}"
            + ".badge.vid{background:rgba(211,47,47,.9)}.badge.new{background:var(--mint);color:#000}"
            + ".starBtn{position:absolute;top:6px;right:6px;background:rgba(10,12,16,.72);border:none;border-radius:8px;padding:3px 7px;font-size:16px;color:#ccc}"
            + ".starBtn.s{color:var(--gold)}"
            + ".chk{position:absolute;bottom:7px;left:7px;width:22px;height:22px;border-radius:50%;border:2px solid #fff;background:rgba(0,0,0,.55);display:none;align-items:center;justify-content:center;font-size:13px;font-weight:900}"
            + ".selecting .chk{display:flex}.card.sel .chk{background:var(--mint);border-color:var(--mint);color:#000}"
            + ".meta{padding:8px 9px;font-size:11.5px;display:flex;justify-content:space-between;align-items:center;gap:6px;color:var(--mut);font-family:ui-monospace,monospace}"
            + ".dl{background:var(--amber);color:#000;text-decoration:none;padding:4px 9px;border-radius:7px;font-weight:800;font-family:system-ui,sans-serif}"
            + "#toast{position:fixed;bottom:18px;left:50%;transform:translateX(-50%);background:#10291e;color:var(--mint);border:1px solid #266b4c;padding:9px 16px;border-radius:18px;font-size:13px;font-weight:700;display:none;z-index:30}"
            + "#lb{position:fixed;inset:0;background:rgba(4,6,10,.94);display:none;flex-direction:column;align-items:center;justify-content:center;z-index:40;padding:16px}"
            + "#lb img,#lb video{max-width:96vw;max-height:78vh;border-radius:10px;background:#000}"
            + ".lbBar{display:flex;gap:10px;margin-top:12px;align-items:center;flex-wrap:wrap;justify-content:center}"
            + "</style></head><body>"
            + "<div class=top><div class=brand><h1>GC100 E-Cam</h1><span id=cnt class=sub>Loading...</span></div>"
            + "<button id=liveBtn class='mint live' onclick='toggleLive()'><span class=dot></span>LIVE TETHER</button></div>"
            + "<div class=bar>"
            + "<button id=fAll class=on onclick='setFilter(0)'>ALL</button>"
            + "<button id=fFav onclick='setFilter(1)'>&#9733; FAVS</button>"
            + "<button id=fVid onclick='setFilter(2)'>VIDEOS</button>"
            + "<button id=selBtn onclick='toggleSel()'>SELECT</button>"
            + "<a id=zipSel class=btn style='display:none;background:var(--mint);color:#000;border-color:var(--mint)' href='#'>ZIP SELECTED (0)</a>"
            + "<a id=zipFav class='btn gold' href='/api/zip?mode=favs'>&#9733; DOWNLOAD FAVS (.ZIP)</a>"
            + "</div><div id=grid class=grid></div><div id=toast></div>"
            + "<div id=lb onclick='if(event.target.id===\"lb\")closeLb()'><div id=lbMedia></div><div class=lbBar>"
            + "<button onclick='stepLb(-1)'>&#9664; PREV</button>"
            + "<button id=lbStar onclick='starLb()'>&#9734; STAR</button>"
            + "<a id=lbDl class=dl href='#' download>SAVE ORIGINAL</a>"
            + "<button onclick='stepLb(1)'>NEXT &#9654;</button>"
            + "<button onclick='closeLb()'>CLOSE</button></div></div>"
            + "<script>"
            + "let items=[],known=new Set(),newNames=new Set(),sel=new Set(),filter=0,selecting=false,live=true,lbIdx=-1,firstLoad=true;"
            + "function fmt(b){return b>1048576?(b/1048576).toFixed(1)+' MB':Math.round(b/1024)+' KB';}"
            + "function toast(m){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(t._tm);t._tm=setTimeout(()=>t.style.display='none',2600);}"
            + "function visible(){return items.filter(x=>filter===0||(filter===1&&x.star)||(filter===2&&x.vid));}"
            + "function setFilter(f){filter=f;document.getElementById('fAll').className=f===0?'on':'';document.getElementById('fFav').className=f===1?'on':'';document.getElementById('fVid').className=f===2?'on':'';render();}"
            + "function toggleLive(){live=!live;const b=document.getElementById('liveBtn');b.className=live?'mint live':'';b.innerHTML='<span class=dot></span>'+(live?'LIVE TETHER':'PAUSED');}"
            + "function toggleSel(){selecting=!selecting;if(!selecting)sel.clear();document.getElementById('selBtn').className=selecting?'mint':'';document.getElementById('grid').className=selecting?'grid selecting':'grid';updateZipSel();render();}"
            + "function updateZipSel(){const a=document.getElementById('zipSel');if(selecting&&sel.size>0){a.style.display='inline-flex';a.textContent='ZIP SELECTED ('+sel.size+')';a.href='/api/zip?files='+encodeURIComponent(Array.from(sel).join(','));}else{a.style.display='none';}}"
            + "async function toggleStar(name,ev){if(ev)ev.stopPropagation();const r=await fetch('/api/star?file='+encodeURIComponent(name));const d=await r.json();const it=items.find(x=>x.name===name);if(it)it.star=d.star;render();if(lbIdx>=0)openLb(lbIdx);}"
            + "function clickCard(idx){const vis=visible(),it=vis[idx];if(!it)return;if(selecting){if(sel.has(it.name))sel.delete(it.name);else sel.add(it.name);updateZipSel();render();}else{openLb(idx);}}"
            + "function openLb(idx){const vis=visible();if(idx<0||idx>=vis.length)return;lbIdx=idx;const it=vis[idx];const m=document.getElementById('lbMedia');m.innerHTML=it.vid?('<video controls autoplay src=\"/photo/'+encodeURIComponent(it.name)+'\"></video>'):('<img src=\"/photo/'+encodeURIComponent(it.name)+'\">');document.getElementById('lbDl').href='/photo/'+encodeURIComponent(it.name)+'?dl=1';const sb=document.getElementById('lbStar');sb.textContent=it.star?'\\u2605 STARRED':'\\u2606 STAR';sb.className=it.star?'gold':'';document.getElementById('lb').style.display='flex';}"
            + "function closeLb(){document.getElementById('lb').style.display='none';document.getElementById('lbMedia').innerHTML='';lbIdx=-1;}"
            + "function stepLb(d){const vis=visible();if(!vis.length)return;openLb((lbIdx+d+vis.length)%vis.length);}"
            + "function starLb(){const vis=visible();if(lbIdx>=0&&vis[lbIdx])toggleStar(vis[lbIdx].name);}"
            + "function render(){const vis=visible();const favCnt=items.filter(x=>x.star).length;document.getElementById('cnt').textContent=items.length+' shots · '+favCnt+' ★';document.getElementById('zipFav').style.display=favCnt>0?'inline-flex':'none';const g=document.getElementById('grid');g.innerHTML=vis.map((it,i)=>{const s=sel.has(it.name)?' sel':'';const b=it.vid?'<span class=\"badge vid\">VID</span>':(newNames.has(it.name)?'<span class=\"badge new\">NEW</span>':'');return '<div class=\"card'+s+'\"><div class=thumbWrap onclick=\"clickCard('+i+')\"><img loading=lazy src=\"/thumb/'+encodeURIComponent(it.name)+'\">'+b+'<button class=\"starBtn'+(it.star?' s':'')+'\" onclick=\"toggleStar(\\''+it.name.replace(/'/g,\"\\\\'\")+'\\',event)\">'+(it.star?'&#9733;':'&#9734;')+'</button><div class=chk>'+(s?'&#10003;':'')+'</div></div><div class=meta><span>'+fmt(it.size)+'</span><a class=dl href=\"/photo/'+encodeURIComponent(it.name)+'?dl=1\" download>Save</a></div></div>';}).join('');}"
            + "async function poll(){try{const r=await fetch('/api/list',{cache:'no-store'});const list=await r.json();let added=0;for(const x of list){if(!known.has(x.name)){known.add(x.name);if(!firstLoad){newNames.add(x.name);added++;}}}const changed=firstLoad||added>0||list.length!==items.length;items=list;firstLoad=false;if(changed)render();if(added>0)toast('New shot arrived ('+added+')');}catch(e){}}"
            + "poll();setInterval(()=>{if(live)poll();},2500);"
            + "</script></body></html>";
    }

    private void writeHeader(OutputStream out, int code, String ct, long len, String disp, String cacheCtrl) throws Exception {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(code == 200 ? " OK\r\n" : " Not Found\r\n");
        h.append("Content-Type: ").append(ct).append("\r\n");
        h.append("Content-Length: ").append(len).append("\r\n");
        if (disp != null) h.append("Content-Disposition: ").append(disp).append("\r\n");
        if (cacheCtrl != null) h.append("Cache-Control: ").append(cacheCtrl).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("ASCII"));
    }

    private void write404(OutputStream out) throws Exception {
        byte[] b = "Not Found".getBytes("ASCII");
        writeHeader(out, 404, "text/plain", b.length, null, "no-store");
        out.write(b);
    }
}
