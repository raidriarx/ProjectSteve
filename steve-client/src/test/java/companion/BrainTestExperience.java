package companion;

import java.nio.file.*;
import java.util.*;

final class BrainTestExperience {
    static void run() throws Exception {
        Path file=Files.createTempDirectory("experience-test").resolve("memory.json");
        try {
            var home=new ExperienceBook.Point("overworld",5,64,-8);
            var far=new ExperienceBook.Point("overworld",100,64,-8);
            var nether=new ExperienceBook.Point("nether",5,64,-8);
            var book=ExperienceBook.load(file);
            book.see("chest",home,3,Map.of("pack:marble",12));
            book.see("chest",home,4,null);
            book.see("furnace",far,3,null);
            book.see("table",nether,3,null);
            book.track("Workshop","Finish marble floor",3);
            book.social("rxdr","chat",3);
            book.social("rxdr","game",3);
            book.result(home,"mine:descend",false,3);
            book.result(home,"mine:descend",false,3);
            book.death(home,3);
            book.death(home,3);
            book.peakTier=3;
            book.save(file);
            book=ExperienceBook.load(file);
            assert book.nearby(home).size()==2;
            assert book.nearby(home).getFirst().contents().get("pack:marble")==12;
            assert book.nearby(nether).size()==1;
            assert book.experience(home,"mine:descend",3)==-2;
            assert book.experience(home,"mine:descend",7)==0;
            assert book.experience(far,"mine:descend",3)==0;
            assert book.danger(home,3).orElseThrow().deaths()==2;
            assert book.danger(nether,3).isEmpty() && book.danger(home,12).isEmpty();
            var s=new ProjectAdvisor.Situation(home,4,20,19,4,2,0,true,false,85,90,false,true);
            var choices=List.of("mine:descend","store:withdraw","craft:shield","craft:pack:pick","invite");
            var available=new ArrayList<>(choices);
            var advisor=new ProjectAdvisor(book,s,available);
            advisor.gear("craft:shield",0,0,true);
            advisor.gear("craft:pack:pick",3,0,false);
            advisor.reserve("pack:steel",2,3,"pack:pick");
            advisor.material("pack:marble",8,null);
            advisor.material("missing",4,"craft:impossible");
            var report=advisor.plan("rxdr",true);
            assert new HashSet<>(available).equals(new HashSet<>(choices));
            assert available.getFirst().equals("craft:pack:pick") && available.get(1).equals("store:withdraw");
            assert available.getLast().equals("mine:descend");
            assert report.get("resume").equals("Finish marble floor");
            assert report.get("checkStorage").toString().contains("pack:marble");
            assert report.get("reserve").toString().startsWith("2/3");
            assert report.get("rxdr").toString().contains("games=1");
            assert !report.get("options").toString().contains("invite");
            book.result(home,"mine:descend",true,4);
            assert book.experience(home,"mine:descend",4)>0;
            book.see("chest",home,4,Map.of());
            assert book.nearby(home).getFirst().contents().isEmpty();
            var hurt=new ProjectAdvisor.Situation(home,4,5,5,0,2,0,false,true,99,99,false,false);
            available=new ArrayList<>(List.of("move:death_loot","interact:bed","invite","move:land","build:work"));
            report=new ProjectAdvisor(book,hurt,available).plan("rxdr",false);
            assert available.getFirst().equals("move:land");
            assert !report.get("options").toString().contains("invite");
            for(int i=0;i<150;i++) book.result(home,"gather:pack:"+i,false,5);
            assert book.lessons.size()==128;
            System.out.println("World memory, risk, social and project tests passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        }
    }
}
