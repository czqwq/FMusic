package com.Lilith.FMusic.dango.fanqie;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Guest audio client, compatible with FanqieReader's chapter metadata and cache. */
public final class ChapterAudio {
    private static final String HOST="api5-normal-sinfonlineb.fqnovel.com";
    private static final String PARAMS="&req_type=0&is_local_book=false&iid=0&device_id="+AudioRequest.DEVICE
        +"&ac=wifi&channel=xiaomi_1967_64&aid=1967&app_name=novelapp&version_code=72432&version_name=7.2.4.32"
        +"&device_platform=android&os=android&ssmix=a&device_type=25053RT47C&device_brand=Redmi&language=zh"
        +"&os_api=36&os_version=16&manifest_version_code=72432&resolution=1280%2A2620&dpi=520"
        +"&update_version_code=72432&host_abi=arm64-v8a&dragon_device_type=phone&pv_player=72432"
        +"&compliance_status=0&need_personal_recommend=1&player_so_load=1&is_android_pad_screen=0"
        +"&client_req_type=1&client_template=0";

    private static void check(BooleanSupplier active,long end) throws IOException {
        if(!active.getAsBoolean() || Thread.currentThread().isInterrupted())throw new CancellationException();
        if(System.nanoTime()>end)throw new SocketTimeoutException();
    }

    private static void receive(URL url,OutputStream output,BooleanSupplier active,Consumer<BookMessage> status,long end) throws Exception {
        boolean metadata=status==null;
        long limit=metadata?2L<<20:64L<<20;
        for(int i=0;i<5;i++){
            check(active,end);
            String host=url.getHost().toLowerCase(Locale.ROOT);
            if(!url.getProtocol().equals("https") || url.getUserInfo()!=null || url.getPort()!=-1 ||
               (metadata ? !host.equals(HOST) : !host.matches("[a-z0-9.-]+[.][a-z]{2,}")))
                throw new IOException("Unsupported media host: "+host);
            // Audio CDN hosts rotate. Never follow a media URL to a local network.
            if(!metadata)for(InetAddress address:InetAddress.getAllByName(host)){
                byte[] ip=address.getAddress();
                if(address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress() || address.isMulticastAddress()
                    || (ip.length==16 && (ip[0]&254)==252)
                    || (ip.length==4 && (ip[0]==0 || (ip[0]==100 && (ip[1]&192)==64))))
                    throw new IOException("Non-public media host");
            }
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            try {
                c.setConnectTimeout(8000);
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Accept-Encoding","identity");
                if(metadata)AudioRequest.configure(c);
                int code=c.getResponseCode();
                if(!metadata && code>=300 && code<400){
                    url=new URL(url,c.getHeaderField("Location"));
                    continue;
                }
                if(code==408 || code==502 || code==503 || code==504 || code==500)
                    throw new SocketException("Audio HTTP "+code);
                if(code!=200)throw new IOException("Audio HTTP "+code);
                long size=c.getContentLengthLong(), done=0, last=0, start=System.nanoTime();
                if(size>limit || size==0)throw new IOException("Invalid response size: "+size);
                try(InputStream in=c.getInputStream()){
                    byte[] buffer=new byte[32768];
                    for(int n;(n=in.read(buffer))!=-1;){
                        check(active,end);
                        done+=n;
                        if(done>limit)throw new IOException("Chapter size limit");
                        output.write(buffer,0,n);
                        long now=System.nanoTime();
                        if(!metadata && (now-start>=400000000L || done==size)){
                            double rate=(done-last)*1e9/Math.max(1,now-start)/1024;
                            String speed=rate>=1024?String.format(Locale.ROOT,"%.2f MB/s",rate/1024):String.format(Locale.ROOT,"%.1f KB/s",rate);
                            status.accept(new BookMessage(speed+"  "+(size>0?done*100/size+"%":done/1024+" KB")));
                            last=done;
                            start=now;
                        }
                    }
                }
                if(done==0 || size>0 && size!=done)throw new EOFException();
                return;
            } finally {c.disconnect();}
        }
        throw new IOException("Too many redirects");
    }

    // FanqieReader lib/fanqie_audio.dart: read the per-stream CENC key supplied by playinfo.
    private static String streamKey(JsonObject row) throws IOException {
        JsonObject model=new JsonParser().parse(row.get("video_model").getAsString()).getAsJsonObject();
        String spade=model.getAsJsonArray("video_list").get(0).getAsJsonObject().getAsJsonObject("encrypt_info").get("spade_a").getAsString();
        byte[] raw=Base64.getDecoder().decode(spade.trim());
        if(raw.length<34)throw new IOException("Missing stream metadata");
        StringBuilder key=new StringBuilder();
        int a=0x55,b=0xf6;
        for(int i=0;i<=32;i++){
            int cur=raw[i+1]&255;
            int decoded=(((i%2==0?b:a)^cur)-Integer.bitCount(i)-21)&255;
            if(i%2==0)b=cur;else a=cur;
            if(i>0)key.append((char)decoded);
        }
        if(!key.toString().matches("[a-fA-F0-9]{32}"))throw new IOException("Invalid stream metadata");
        return key.toString();
    }

    public static void fetch(String book,String id,String tone,Path target,BooleanSupplier active,Consumer<BookMessage> status) throws Exception {
        if(!book.matches("[0-9]{15,19}") || !id.matches("[0-9]{15,19}") || !tone.matches("[0-9]{1,6}"))
            throw new IllegalArgumentException("Invalid chapter");
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        for(int attempt=0;;attempt++){
            check(active,end);
            try {
                download(book,id,tone,target,active,status,end);
                return;
            } catch(SocketException | SocketTimeoutException | UnknownHostException | EOFException e){
                if(attempt>=2)throw e;
                check(active,end);
                status.accept(new BookMessage("Network interrupted. Retrying %s/2", attempt + 1));
                for(int n=0;n<(5<<attempt);n++){
                    Thread.sleep(100);
                    check(active,end);
                }
            }
        }
    }

    private static void download(String book,String id,String tone,Path target,BooleanSupplier active,
                                 Consumer<BookMessage> status,long end) throws Exception {
        status.accept(new BookMessage("Fetching audio…"));
        URL endpoint=new URL("https://"+HOST+"/reading/reader/audio/playinfo/?book_id="+book+"&item_ids="+id+"&tone_id="+tone+PARAMS);
        ByteArrayOutputStream meta=new ByteArrayOutputStream();
        receive(endpoint,meta,active,null,end);
        JsonObject response=new JsonParser().parse(new String(meta.toByteArray(),UTF_8)).getAsJsonObject();
        int code=response.get("code").getAsInt();
        if(code!=0)throw new IOException("Audio service code "+code);
        JsonObject row=response.getAsJsonArray("data").get(0).getAsJsonObject();
        String url=row.get(row.has("main_url")?"main_url":"backup_url").getAsString();
        URL media=new URL(url.replaceFirst("^http:","https:"));
        String key = row.has("is_encrypt") && row.get("is_encrypt").getAsBoolean() ? streamKey(row) : null;
        Path dir = target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir,"chapter-", ".part");
        try {
            status.accept(new BookMessage("Connecting to audio server…"));
            try(OutputStream out=Files.newOutputStream(tmp)){receive(media,out,active,status,end);}
            check(active,end);
            status.accept(new BookMessage("Preparing audio…"));
            byte[] data = Files.readAllBytes(tmp);
            new ChapterTrack(data).prepare(key,active);
            check(active,end);
            Files.write(tmp,data);
            Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}
