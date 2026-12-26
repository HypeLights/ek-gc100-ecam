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
import java.io.InputStream;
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
 *   GET /                         -> The phone page: live gallery, favorites, videos, selecting and saving
 *   GET /font/title|text|bold     -> The camera's typefaces from the app's assets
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
            } else if (path.startsWith("/font/")) {
                byte[] font = readFont(path.substring(6));
                if (font != null) {
                    writeHeader(out, 200, "font/otf", font.length, null, "public, max-age=86400");
                    out.write(font);
                } else {
                    write404(out);
                }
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

    /** The page uses the camera's own typefaces. A build without Gotham falls back to Atkinson Bold for headings. */
    private byte[] readFont(String key) {
        if (appCtx == null) return null;
        String[] files = "title".equals(key) ? new String[]{"Gotham-Medium.otf", "AtkinsonHyperlegible-Bold.ttf"}
                : "text".equals(key) ? new String[]{"AtkinsonHyperlegible-Regular.ttf"}
                : "bold".equals(key) ? new String[]{"AtkinsonHyperlegible-Bold.ttf"} : new String[0];
        for (String file : files) {
            InputStream in = null;
            try {
                in = appCtx.getAssets().open("fonts/" + file);
                ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
                return baos.toByteArray();
            } catch (Throwable ignored) {
            } finally {
                try { if (in != null) in.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /** Same look and words as the camera's own screens. Source and preview: build/film/v5/web/phone.html. */
    private String buildWebAppHtml() {
        return "<!doctype html><html lang=en><head><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><meta name=theme-color content='#0e0e0d'>"
            + "<title>E-Cam</title><style>"
            + "@font-face{font-family:Title;src:url(/font/title)}@font-face{font-family:Text;src:url(/font/text)}@font-face{font-family:Text;font-weight:700;src:url(/font/bold)}"
            + ":root{--page:#0e0e0d;--box:#1d1d1b;--box2:#2a2a28;--paper:#f6f2e9;--quiet:#a9b3b1;--amber:#ffb763;--tint:#3a2a18;--mint:#92e2c2;--cream:#fff4d9;--red:#ff552f}"
            + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}body{margin:0;background:var(--page);color:var(--paper);font:16px/1.3 Text,system-ui,sans-serif;padding:18px 16px 104px}"
            + "button,a{font:inherit;color:inherit;background:none;border:0;padding:0;text-decoration:none;cursor:pointer}"
            + ".top{display:flex;align-items:center;gap:13px;margin-bottom:18px}.logo{width:50px;height:50px;flex:none}h1{margin:0;font:500 27px/1.1 Title,Text,sans-serif;letter-spacing:-.4px}.sub{color:var(--quiet);font-size:15px;margin-top:3px}"
            + ".live{margin-left:auto;display:flex;align-items:center;gap:8px;background:var(--box);border-radius:12px;height:44px;padding:0 15px;font-size:15px;color:var(--quiet)}.dot{width:9px;height:9px;border-radius:50%;background:#6b6f6c}.live.on{color:var(--paper)}.live.on .dot{background:var(--mint)}"
            + ".tabs{display:flex;gap:4px;background:var(--box);border-radius:14px;padding:4px;margin-bottom:16px;max-width:560px}.tabs button{flex:1;height:42px;border-radius:11px;color:var(--quiet);font-size:15px;white-space:nowrap}.tabs .on{background:var(--tint);color:var(--amber);font-weight:700}"
            + ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(165px,1fr));gap:14px 10px}.pic{position:relative;aspect-ratio:4/3;border-radius:12px;overflow:hidden;background:var(--box);cursor:pointer}.pic img{width:100%;height:100%;object-fit:cover;display:block}"
            + ".star{position:absolute;top:0;right:0;width:46px;height:44px;display:grid;place-items:center}.star svg{width:23px;height:23px;fill:rgba(14,14,13,.35);stroke:#fff;stroke-width:1.8;stroke-linejoin:round;filter:drop-shadow(0 1px 2px rgba(0,0,0,.5))}.star.s svg{fill:var(--amber);stroke:var(--amber)}"
            + ".tag{position:absolute;left:8px;top:8px;background:var(--amber);color:#161615;font-weight:700;font-size:13px;line-height:1;padding:6px 9px;border-radius:8px}.tag.vid{background:rgba(14,14,13,.72);color:var(--paper)}"
            + ".chk{position:absolute;left:9px;bottom:9px;width:27px;height:27px;border-radius:50%;border:2px solid #fff;background:rgba(14,14,13,.45);display:none;place-items:center;font-weight:700;color:#161615}.selecting .chk{display:grid}.sel .chk{background:var(--amber);border-color:var(--amber)}.sel .pic{outline:3px solid var(--amber);outline-offset:-3px}"
            + ".meta{display:flex;align-items:center;justify-content:space-between;padding:0 2px 0 3px;height:38px}.film{font-size:15px}.film span{color:var(--quiet);font-size:14px;margin-left:7px}.save{color:var(--amber);font-size:15px;font-weight:700;height:38px;display:flex;align-items:center;padding-left:14px}"
            + ".bar{position:fixed;left:0;right:0;bottom:0;padding:26px 16px 20px;background:linear-gradient(transparent,var(--page) 45%);display:flex;justify-content:center;pointer-events:none}.big{pointer-events:auto;height:52px;border-radius:14px;padding:0 24px;background:var(--box2);font-weight:700;display:flex;align-items:center}.big.go{background:var(--amber);color:#161615}"
            + "#toast{position:fixed;left:50%;bottom:92px;transform:translateX(-50%);background:var(--box2);border-radius:12px;padding:12px 18px;font-size:15px;white-space:nowrap;display:none;z-index:30}"
            + "#lb{position:fixed;inset:0;background:rgba(10,10,9,.96);display:none;flex-direction:column;align-items:center;justify-content:center;gap:16px;z-index:40;padding:14px}#lb img,#lb video{max-width:96vw;max-height:76vh;border-radius:12px;background:#000}.row{display:flex;gap:8px}.row>*{height:48px;min-width:56px;padding:0 16px;border-radius:12px;background:var(--box2);display:flex;align-items:center;justify-content:center;font-size:15px}.row .go{background:var(--amber);color:#161615;font-weight:700}.row .s{color:var(--amber)}"
            + "</style></head><body>"
            + "<div class=top><svg class=logo viewBox='0 0 236 236'><rect width=236 height=236 rx=43 fill='#1d1d1b'/><g transform='translate(118 118) rotate(-15)' fill='#fff4d9'><path d='M67.83 4.74A68 68 0 1 0 53.58 41.86' fill=none stroke='#fff4d9' stroke-width=31 /><path d='M-72-14H83V13H-72z'/><circle cy=-33 r=13 fill='#ff552f'/></g></svg>"
            + "<div><h1>E-Cam</h1><div id=cnt class=sub>Looking for photos</div></div><button id=liveBtn class='live on' onclick='toggleLive()'><span class=dot></span><span id=liveTxt>Live</span></button></div>"
            + "<div class=tabs><button id=fAll class=on onclick='setFilter(0)'>All</button><button id=fFav onclick='setFilter(1)'>Favorites</button><button id=fVid onclick='setFilter(2)'>Videos</button><button id=selBtn onclick='toggleSel()'>Select</button></div>"
            + "<div id=grid class=grid></div><div class=bar><a id=zipSel class='big go' style='display:none' href='#'>Save</a><a id=zipFav class=big style='display:none' href='/api/zip?mode=favs'>Save favorites</a></div><div id=toast></div>"
            + "<div id=lb onclick='if(event.target.id==\"lb\")closeLb()'><div id=lbMedia></div><div class=row><button onclick='stepLb(-1)'>Back</button><button id=lbStar onclick='starLb()'>Favorite</button><a id=lbDl class=go href='#' download>Save</a><button onclick='stepLb(1)'>Next</button><button onclick='closeLb()'>Close</button></div></div>"
            + "<script>"
            + "let items=[],known=new Set(),fresh=new Set(),sel=new Set(),filter=0,selecting=false,live=true,lbIdx=-1,first=true;const $=i=>document.getElementById(i),enc=encodeURIComponent;"
            + "const STAR='<svg viewBox=\"0 0 24 24\"><path d=\"M12 2.8l2.8 5.9 6.4.8-4.7 4.4 1.2 6.4-5.7-3.1-5.7 3.1 1.2-6.4L2.8 9.5l6.4-.8z\"/></svg>';"
            + "function mb(b){return b>1048576?(b/1048576).toFixed(1)+' MB':Math.round(b/1024)+' KB';}"
            + "function film(n){if(/^PANO/.test(n))return 'Panorama';const m=n.match(/^IMG_([A-Z][A-Z0-9_]*?)_\\d{8}/);return m?m[1].toLowerCase().split('_').map(w=>w[0].toUpperCase()+w.slice(1)).join(' '):/mp4$/i.test(n)?'Video':'Photo';}"
            + "function toast(m){const t=$('toast');t.textContent=m;t.style.display='block';clearTimeout(t._t);t._t=setTimeout(()=>t.style.display='none',2600);}"
            + "function visible(){return items.filter(x=>filter===0||(filter===1&&x.star)||(filter===2&&x.vid));}"
            + "function setFilter(f){filter=f;['fAll','fFav','fVid'].forEach((k,i)=>$(k).className=i===f?'on':'');render();}"
            + "function toggleLive(){live=!live;$('liveBtn').className=live?'live on':'live';$('liveTxt').textContent=live?'Live':'Paused';}"
            + "function toggleSel(){selecting=!selecting;if(!selecting)sel.clear();$('selBtn').className=selecting?'on':'';$('selBtn').textContent=selecting?'Cancel':'Select';render();}"
            + "function bars(){const n=sel.size,a=$('zipSel'),f=items.some(x=>x.star);a.style.display=selecting&&n?'flex':'none';a.textContent='Save '+n+(n===1?' photo':' photos');a.href='/api/zip?files='+enc([...sel].join(','));$('zipFav').style.display=!selecting&&f?'flex':'none';}"
            + "async function star(name,ev){if(ev)ev.stopPropagation();const d=await(await fetch('/api/star?file='+enc(name))).json(),it=items.find(x=>x.name===name);if(it)it.star=d.star;render();if(lbIdx>=0)openLb(lbIdx);}"
            + "function tap(i){const it=visible()[i];if(!it)return;if(selecting){sel.has(it.name)?sel.delete(it.name):sel.add(it.name);render();}else openLb(i);}"
            + "function openLb(i){const v=visible();if(i<0||i>=v.length)return;lbIdx=i;const it=v[i],u='/photo/'+enc(it.name);$('lbMedia').innerHTML=it.vid?'<video controls autoplay src=\"'+u+'\"></video>':'<img src=\"'+u+'\">';$('lbDl').href=u+'?dl=1';$('lbStar').className=it.star?'s':'';$('lb').style.display='flex';}"
            + "function closeLb(){$('lb').style.display='none';$('lbMedia').innerHTML='';lbIdx=-1;}"
            + "function stepLb(d){const v=visible();if(v.length)openLb((lbIdx+d+v.length)%v.length);}"
            + "function starLb(){const v=visible();if(lbIdx>=0&&v[lbIdx])star(v[lbIdx].name);}"
            + "function render(){const v=visible(),n=items.length;$('cnt').textContent=n+(n===1?' photo or video':' photos and videos');$('grid').className=selecting?'grid selecting':'grid';$('grid').innerHTML=v.map((it,i)=>{const s=sel.has(it.name),q=it.name.replace(/'/g,\"\\\\'\");return '<div class=\"'+(s?'sel':'')+'\"><div class=pic onclick=\"tap('+i+')\"><img loading=lazy src=\"/thumb/'+enc(it.name)+'\">'+(fresh.has(it.name)?'<span class=tag>New</span>':it.vid?'<span class=\"tag vid\">Video</span>':'')+'<button class=\"star'+(it.star?' s':'')+'\" aria-label=Favorite onclick=\"star(\\''+q+'\\',event)\">'+STAR+'</button><div class=chk>'+(s?'&#10003;':'')+'</div></div><div class=meta><div class=film>'+film(it.name)+'<span>'+mb(it.size)+'</span></div><a class=save href=\"/photo/'+enc(it.name)+'?dl=1\" download>Save</a></div></div>';}).join('');bars();}"
            + "async function poll(){try{const l=await(await fetch('/api/list',{cache:'no-store'})).json();let a=0;for(const x of l)if(!known.has(x.name)){known.add(x.name);if(!first){fresh.add(x.name);a++;}}const c=first||a||l.length!==items.length;items=l;first=false;if(c)render();if(a)toast(a===1?'1 new photo':a+' new photos');}catch(e){}}"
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
