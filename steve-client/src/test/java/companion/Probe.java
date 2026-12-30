package companion;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.math.Vec3d;

public class Probe implements ClientModInitializer {
    volatile byte[] picture;
    void viewer() {
        try {
            var http=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",18485),8);
            http.createContext("/",exchange->{
                try(exchange) {
                    boolean frame=exchange.getRequestURI().getPath().equals("/frame.png");
                    boolean journal=exchange.getRequestURI().getPath().equals("/journal.json");
                    byte[] data=frame?picture:journal?Journal.snapshot:java.nio.file.Files.readAllBytes(java.nio.file.Path.of("viewer.html"));
                    if(data==null || !exchange.getRequestMethod().equals("GET")) { exchange.sendResponseHeaders(404,-1);return; }
                    exchange.getResponseHeaders().set("Content-Type",frame?"image/png":journal?"application/json; charset=utf-8":"text/html; charset=utf-8");
                    exchange.getResponseHeaders().set("Cache-Control","no-store");
                    exchange.sendResponseHeaders(200,data.length);
                    exchange.getResponseBody().write(data);
                }
            });
            http.start();
            Runtime.getRuntime().addShutdownHook(new Thread(()->http.stop(0)));
        } catch(Exception ex) { throw new RuntimeException(ex); }
    }
    int ticks, deadTicks, rearmTick;
    long started;
    Process encoder;
    byte[] rgba;
    final java.util.concurrent.ExecutorService pngPool=java.util.concurrent.Executors.newSingleThreadExecutor(r->{
        var t=new Thread(r,"steve-frame-encode"); t.setDaemon(true); return t;
    });
    final java.util.concurrent.atomic.AtomicBoolean encodingFrame=new java.util.concurrent.atomic.AtomicBoolean(false);
    void frame(net.minecraft.client.MinecraftClient c) {
        String ffmpeg=System.getProperty("steve.ffmpeg");
        if(ffmpeg==null) return;
        try(var shot=net.minecraft.client.util.ScreenshotRecorder.takeScreenshot(c.getFramebuffer())) {
            if(encoder==null) {
                encoder=new ProcessBuilder(ffmpeg,"-nostdin","-loglevel","error","-y","-f","rawvideo",
                    "-pix_fmt","rgba","-s",shot.getWidth()+"x"+shot.getHeight(),"-r","20","-i","pipe:0",
                    "-c:v","libx264","-threads","4","-preset","veryfast","-crf","22","-pix_fmt","yuv420p",
                    "-movflags","+faststart","Steve-gameplay.mp4").redirectError(ProcessBuilder.Redirect.INHERIT).start();
                rgba=new byte[shot.getWidth()*shot.getHeight()*4];
            }
            java.nio.ByteBuffer.wrap(rgba).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(shot.copyPixelsRgba());
            encoder.getOutputStream().write(rgba);
        } catch(java.io.IOException ex) { throw new RuntimeException(ex); }
    }
    Vec3d start;
    public void onInitializeClient() {
        boolean live=Boolean.getBoolean("steve.live");
        if(live) viewer();
        ClientTickEvents.END_CLIENT_TICK.register(c->{
            if(live && java.nio.file.Files.exists(c.runDirectory.toPath().resolve("stop.live"))) { c.scheduleStop();return; }
            if(Boolean.getBoolean("steve.titleTest") && c.currentScreen instanceof net.minecraft.client.gui.screen.TitleScreen && c.getOverlay()==null) {
                if(++ticks==40) { System.out.println("STEVE PACK TITLE PASS"); c.scheduleStop(); }
                return;
            }
            if(Boolean.getBoolean("steve.demo")) {
                if(c.world==null || c.player==null) return;
                if(live && c.currentScreen instanceof net.minecraft.client.gui.screen.DeathScreen) {
                    if(++deadTicks==60) {
                        System.out.println("DEMO RESPAWNING Steve after Hard-mode death");
                        c.player.requestRespawn();
                        deadTicks=0;
                        rearmTick=ticks+50;
                    }
                    return;
                }
                deadTicks=0;
                if(!live && c.currentScreen!=null) return;
                ticks++;
                if(live && rearmTick>0 && ticks==rearmTick) {
                    rearmTick=0;
                    c.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK);
                    KeyBinding.onKeyPressed(InputUtil.Type.KEYSYM.createFromCode(297));
                }
                if(live && ticks%10==0 && encodingFrame.compareAndSet(false,true)) {
                    var shot=net.minecraft.client.util.ScreenshotRecorder.takeScreenshot(c.getFramebuffer());
                    pngPool.execute(()->{
                        try(shot) {
                            byte[] bytes=shot.getBytes();
                            picture=bytes;
                            Mind.gameFrame=bytes;
                        } catch(java.io.IOException ignored) {
                        } finally {
                            encodingFrame.set(false);
                        }
                    });
                }
                frame(c);
                if(ticks==1) {
                    c.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK);
                    System.out.println("DEMO SPAWN "+c.player.getPos());
                }
                if(ticks==60) {
                    started=System.nanoTime();
                    KeyBinding.onKeyPressed(InputUtil.Type.KEYSYM.createFromCode(297));
                }
                if(ticks==25 || ticks==1300 || ticks==3500 || ticks==5500)
                    net.minecraft.client.util.ScreenshotRecorder.saveScreenshot(c.runDirectory,c.getFramebuffer(),msg->{});
                if(ticks%200==0) System.out.println("DEMO "+ticks+" "+c.player.getPos()+" health "+c.player.getHealth());
                if(!live && started!=0 && System.nanoTime()-started>=300_000_000_000L) {
                    System.out.println("DEMO COMPLETE "+c.player.getPos());
                    if(encoder!=null) try {
                        encoder.getOutputStream().close();
                        System.out.println("VIDEO EXIT "+encoder.waitFor());
                    } catch(Exception ex) { throw new RuntimeException(ex); }
                    c.scheduleStop();
                }
                return;
            }
            if(c.world==null || c.player==null || c.currentScreen!=null) return;
            ticks++;
            if(ticks==60) {
                start=c.player.getPos();
                KeyBinding.onKeyPressed(InputUtil.Type.KEYSYM.createFromCode(297));
            }
            if(ticks%100==0) System.out.println("STEVE PROBE "+ticks+" "+c.player.getPos());
            if(ticks>300 && start.distanceTo(c.player.getPos())>4) {
                System.out.println("STEVE WALK PASS "+start+" to "+c.player.getPos());
                c.scheduleStop();
            }
            if(ticks>850) c.scheduleStop();
        });
    }
}


