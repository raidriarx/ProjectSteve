package companion;

import java.util.*;
import java.nio.file.*;
import java.io.*;

final class Brain {
    enum Act { REST, SCOUT, INSPECT, VISIT, TAG, EVADE, EAT, DEFEND }
    record Scene(double distance, boolean danger, boolean weak, boolean hungry,
                 boolean food, String sight, boolean together, boolean nearSight) {}
    final Properties memory = new Properties();
    final Path file;
    final Deque<String> recent = new ArrayDeque<>();
    Act act = Act.REST;
    int boredom = 42, social = 20, joy, seconds, until, inviteUntil, nextInvite = 12;
    int homeSeconds;
    int quietUntil, tagStart, lastFind = -100, lastEncounter = -100;
    String invitation = "", line = "", focus = "";
    boolean tagging;
    Brain(Path file) {
        this.file = file;
        if (Files.exists(file)) try (var in = Files.newInputStream(file)) {
            memory.load(in);
            String prev = memory.getProperty("previous", "");
            String last = memory.getProperty("last", "");
            if (!prev.isBlank()) recent.addLast(prev);
            if (!last.isBlank() && !last.equals(prev)) recent.addLast(last);
        } catch (IOException e) { System.err.println(e); }
    }
    void remember(String moment) {
        memory.setProperty("previous", memory.getProperty("last", ""));
        memory.setProperty("last", moment);
        if (!moment.isBlank() && (recent.isEmpty() || !recent.peekLast().equals(moment))) {
            recent.addLast(moment);
            while (recent.size() > 5) recent.removeFirst();
        }
        try {
            Files.createDirectories(file.getParent());
            try (var out = Files.newOutputStream(file)) { memory.store(out, "Shared outings"); }
        } catch (IOException e) { System.err.println(e); }
    }
    int preference(String game) { return Integer.parseInt(memory.getProperty(game, "0")); }
    void reward(int n) {
        joy = Math.min(100, joy+n);
        boredom = Math.max(0,boredom-n);
    }
    /** Home/creation comfort: using what Steve built brings joy & calm early, while daytime lingering builds healthy boredom. */
    void updateHomeMood(boolean atHome,boolean nightOrSunset,boolean healthy) {
        if(!atHome) {
            homeSeconds=0;
            return;
        }
        homeSeconds++;
        if(nightOrSunset || !healthy) {
            if(homeSeconds%15==1) joy=Math.min(100,joy+4);
            if(homeSeconds<=60) boredom=Math.max(0,boredom-1);
        } else {
            // Brief contentment from being home, then boredom rises steadily so Steve heads back out!
            if(homeSeconds<=20 && homeSeconds%10==1) joy=Math.min(100,joy+3);
            if(homeSeconds>25) boredom=Math.min(100,boredom+2);
        }
    }
    void choose(Act a,int duration) { act=a; until=seconds+duration; }
    void reply(String msg) {
        String s=msg.trim().toLowerCase(Locale.ROOT);
        social=0; quietUntil=0;
        if (s.matches("(no|nah|later|yes|yeah|ok|sure|yep)[.!]?") && seconds<inviteUntil) {
            boolean yes=!s.matches("(no|nah|later)[.!]?");
            memory.setProperty(invitation,String.valueOf(Math.clamp(preference(invitation)+(yes?1:-1),-4,4)));
            inviteUntil=0;
            remember(yes?"We picked "+invitation+" together.":"We passed on "+invitation+".");
            if (!yes) { line="Okay, I'll let you pick the next one."; nextInvite=seconds+180; return; }
            reward(25);
            s=invitation;
        }
        switch(s) {
            case "tag" -> {
                tagStart=seconds;
                tagging=true;
                line="You're it! Give me three seconds, then get within two blocks.";
                choose(Act.TAG,25);
            }
            case "explore" -> { tagging=false; line="Let's see what's over here."; choose(Act.SCOUT,15); }
            case "stop", "wait" -> {
                tagging=false; inviteUntil=0; quietUntil=seconds+60; choose(Act.REST,60);
                line="I'll hang here for a minute.";
            }
            case "come" -> { tagging=false; choose(Act.VISIT,15); line="On my way."; }
            case "memory", "remember" -> line=memory.getProperty("last","We're just getting started.");
            case "mood" -> line="Current activity: "+act.name().toLowerCase(Locale.ROOT)+
                " | boredom "+boredom+" | joy "+joy+" | social need "+social;
            default -> line="Hey! I'm up for tag or a little exploring. What do you think?";
        }
    }
    void tick(Scene w) {
        seconds++;
        joy=Math.max(0,joy-1);
        social=Math.clamp(social+(w.together?-3:2),0,100);
        boredom=Math.min(100,boredom+(act==Act.REST?3:1));
        if (w.danger) {
            if (tagging) line="Time out. We've got trouble.";
            tagging=false; inviteUntil=0;
            choose(w.weak?Act.EVADE:Act.DEFEND,1);
            lastEncounter=seconds;
            return;
        }
        if (seconds-lastEncounter==4 && w.together) {
            reward(20);
            remember("We got through a fight together.");
            line="That got close. You okay?";
        }
        if (w.hungry && w.food) { tagging=false; choose(Act.EAT,1); return; }
        if (seconds<quietUntil) { choose(Act.REST,1); return; }
        if (tagging && !Double.isFinite(w.distance)) { tagging=false; choose(Act.REST,1); }
        if (tagging) {
            if (seconds-tagStart>=3 && w.distance<=2.2 || seconds-tagStart>=25) {
                String result=w.distance<=2.2?"You caught me in "+(seconds-tagStart)+" seconds!":"I made it 25 seconds without getting tagged!";
                tagging=false; reward(65); remember(result); line=result; choose(Act.REST,5);
                nextInvite=seconds+90;
            }
            return;
        }
        
        if (w.nearSight && !w.sight.isEmpty() && !memory.containsKey("seen."+w.sight.split(" at ")[0]) && seconds-lastFind>=30) {
            lastFind=seconds; reward(38);
            memory.setProperty("seen."+w.sight.split(" at ")[0],w.sight);
            remember((w.together?"We spotted ":"I found ")+w.sight);
            if (w.together && line.isEmpty()) line=memory.getProperty("last");
            choose(Act.INSPECT,4);
            focus=w.sight;
            return;
        }
        if (seconds>=nextInvite && w.together && boredom+joy/2>=55 && line.isEmpty()) {
            int bias=preference("tag")-preference("explore");
            invitation=Math.random()<.45+.05*bias+joy*.002?"tag":"explore";
            line=invitation.equals("tag")?"Bet you can't catch me in 25 seconds. Play tag?":"I want to see what's past here. Come explore?";
            inviteUntil=seconds+30; nextInvite=seconds+120;
            choose(Act.REST,6);
        }
        if (seconds<until) return;
        if (social>=65 && w.distance<10 && w.distance>4 && Math.random()<0.25) choose(Act.VISIT,5);
        else if (!w.sight.isEmpty() && !w.sight.equals(focus)) { focus=w.sight; choose(Act.INSPECT,8); }
        else if (boredom>=55) { choose(Act.SCOUT,9); boredom=Math.max(0,boredom-20); }
        else choose(Act.REST,4);
    }
}


