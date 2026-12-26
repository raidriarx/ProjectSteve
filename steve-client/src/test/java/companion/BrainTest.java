package companion;
import java.nio.file.*;
import static companion.Brain.Act.*;
public class BrainTest {
 public static void main(String[] args) throws Exception {
    Path dir=Files.createTempDirectory("steve");
    var path=dir.resolve("journal");
    Brain b=new Brain(path);
    var solo=new Brain.Scene(Double.POSITIVE_INFINITY,false,false,false,false,"",false,false);
    var together=new Brain.Scene(2,false,false,false,false,"",true,false);
    boolean explored=false;
    for(int i=0;i<120;i++) {
        b.tick(solo);
        assert b.act!=VISIT;
        explored|=b.act==SCOUT;
    }
    assert explored;
    b.tick(new Brain.Scene(2,false,false,false,false,"Fox at 5, 72, 3",true,true));
    assert new Brain(path).memory.getProperty("last").contains("Fox");
    b.line="";
    for(int i=0;i<100 && b.inviteUntil==0;i++) b.tick(together);
    assert b.inviteUntil>0;
    b.reply("yes");
    assert new Brain(path).preference(b.invitation)==1;
    b.reply("tag");
    for(int i=0;i<3;i++) b.tick(together);
    assert !b.tagging && b.line.contains("caught");
    b.reply("tag");
    b.tick(new Brain.Scene(2,true,true,false,false,"",true,false));
    assert b.act==EVADE && !b.tagging;
    b.tick(new Brain.Scene(2,false,false,true,true,"",true,false));
    assert b.act==EAT;
    var bad=Mind.parse("{\"action\":\"op\",\"speech\":\"/kill\"}");
    assert bad.action().equals("continue") && bad.speech().isEmpty();
    Files.delete(path); Files.delete(dir);
    System.out.println("Companion tests passed");
 }
}
