package companion;

import java.nio.file.*;
import java.util.*;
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
            assert b.boredom>=0 : "Boredom went negative: "+b.boredom;
            explored|=b.act==SCOUT;
        }
        assert explored;

        // High joy + low boredom must never drive boredom negative.
        b.joy=90; b.boredom=5; b.until=0;
        b.tick(solo);
        assert b.boredom>=0 : "Boredom went negative on high joy: "+b.boredom;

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

        // Mind parsing, sanitization, think-tag stripping, and deduplication checks.
        var bad=Mind.parse("{\"action\":\"op\",\"speech\":\"/kill\",\"journal\":\"ok\"}");
        assert bad.action().equals("continue") && bad.speech().isEmpty() && bad.journal().equals("ok");

        var thought=Mind.parse("<think>internal reasoning</think>\n{\"action\":\"camp\",\"speech\":\"\",\"journal\":\"Heading back to camp before dusk.\"}");
        assert thought.action().equals("camp") && thought.journal().equals("Heading back to camp before dusk.");

        assert Mind.similar("Scout's eye on camp.", "Scout\u2019s eye on camp.");
        assert Mind.similar("Heading back to shelter at camp now.", "Heading back to shelter at camp.");
        assert !Mind.similar("Heading back to shelter before sunset.", "Mining cobblestone near the workbench.");

        // Loopback enforcement & chat request structure.
        assert Mind.loopbackEndpoint("http://evil.example.com:11434").getHost().equals("127.0.0.1");
        var req=Mind.request(Map.of("available",List.of("continue","rest")),null);
        assert req.uri().getPath().equals("/api/chat");

        Files.delete(path); Files.delete(dir);
        System.out.println("Companion tests passed");
    }
}
