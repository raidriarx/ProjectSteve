package companion;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Persistent self-modifiable mindset, multi-step Master Plan, behavioral tuning weights,
 * and LLM-authored freeform 3D build blueprint.
 *
 * Long Think mode ("ponder") can read and reshape every field here, allowing the agent to
 * genuinely alter its own habits, priorities, and architectural ambitions over time.
 */
final class Mindset {
    static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();

    static final class Tuning {
        int homeFocus=65;          // 0..100: desire to consolidate & live at home
        int buildFocus=70;         // 0..100: commitment to gathering & finishing custom builds
        int mineFocus=45;          // 0..100: appetite for deep mining
        int farmFocus=55;          // 0..100: appetite for sustainable crops & husbandry
        int exploreFocus=45;       // 0..100: curiosity for scouting new terrain
        int cautionBias=55;        // 0..100: defensive caution vs boldness
        int stationDiscipline=85;  // 0..100: keep stations at home instead of scattering tables/chests
        int ponderIntervalSec=180; // 60..600: natural cadence between voluntary Long Think pauses

        void clamp() {
            homeFocus=Math.clamp(homeFocus,0,100);
            buildFocus=Math.clamp(buildFocus,0,100);
            mineFocus=Math.clamp(mineFocus,0,100);
            farmFocus=Math.clamp(farmFocus,0,100);
            exploreFocus=Math.clamp(exploreFocus,0,100);
            cautionBias=Math.clamp(cautionBias,0,100);
            stationDiscipline=Math.clamp(stationDiscipline,0,100);
            ponderIntervalSec=Math.clamp(ponderIntervalSec,60,600);
        }

        Map<String,Integer> toMap() {
            var m=new LinkedHashMap<String,Integer>();
            m.put("homeFocus",homeFocus);
            m.put("buildFocus",buildFocus);
            m.put("mineFocus",mineFocus);
            m.put("farmFocus",farmFocus);
            m.put("exploreFocus",exploreFocus);
            m.put("cautionBias",cautionBias);
            m.put("stationDiscipline",stationDiscipline);
            m.put("ponderIntervalSec",ponderIntervalSec);
            return m;
        }
    }

    /**
     * Freeform LLM-authored 3D voxel blueprint:
     * - palette: single-char token -> Minecraft block/item id (e.g. "W":"oak_planks", "L":"oak_log", "D":"oak_door", ".":"air").
     * - layers: layers.get(dy) = list of Z rows (north->south), each string of X chars (west->east).
     *   Spaces (' ') leave existing world blocks untouched; '.' clears to air.
     */
    static final class BuildBlueprint {
        String name="Custom Build";
        int anchorX, anchorY, anchorZ;
        boolean hasAnchor;
        boolean isHome;
        Map<String,String> palette=new LinkedHashMap<>();
        List<List<String>> layers=new ArrayList<>();

        static final int MAX_XZ=13;
        static final int MAX_Y=10;

        boolean valid() {
            if(layers==null || layers.isEmpty() || layers.size()>MAX_Y) return false;
            if(palette==null || palette.isEmpty()) return false;
            int w=widthX(), d=depthZ();
            // Reject degenerate 1-block-thin lines; homes need a real walkable interior footprint!
            if(w<3 || d<3) return false;
            if(isHome && (w<4 || d<4 || layers.size()<3)) return false;
            int solidCells=0, interiorAir=0;
            for(var layer:layers) {
                if(layer==null || layer.isEmpty() || layer.size()>MAX_XZ) return false;
                for(var row:layer) {
                    if(row==null || row.length()>MAX_XZ) return false;
                    for(int i=0;i<row.length();i++) {
                        char ch=row.charAt(i);
                        if(ch==' ') continue;
                        if(ch=='.') { interiorAir++; continue; }
                        String blockId=palette.get(String.valueOf(ch));
                        if(blockId!=null && !blockId.isBlank() && !"air".equalsIgnoreCase(blockId)) solidCells++;
                    }
                }
            }
            if(isHome && interiorAir<4) return false;
            return solidCells>=8 && solidCells<=650;
        }

        void sanitize() {
            if(name==null || name.isBlank()) name="Custom Build";
            if(name.length()>48) name=name.substring(0,48).strip();
            if(palette==null) palette=new LinkedHashMap<>();
            var cleanPal=new LinkedHashMap<String,String>();
            for(var e:palette.entrySet()) {
                if(e.getKey()==null || e.getKey().length()!=1 || e.getValue()==null || e.getValue().isBlank()) continue;
                cleanPal.put(e.getKey(),e.getValue().toLowerCase(Locale.ROOT).strip().replace(' ','_'));
            }
            palette=cleanPal;
            if(layers==null) layers=new ArrayList<>();
            if(layers.size()>MAX_Y) layers=new ArrayList<>(layers.subList(0,MAX_Y));
            var cleanLayers=new ArrayList<List<String>>();
            for(var layer:layers) {
                if(layer==null) continue;
                var cleanRows=new ArrayList<String>();
                for(int z=0;z<Math.min(MAX_XZ,layer.size());z++) {
                    String row=Objects.toString(layer.get(z),"");
                    if(row.length()>MAX_XZ) row=row.substring(0,MAX_XZ);
                    cleanRows.add(row);
                }
                if(!cleanRows.isEmpty()) cleanLayers.add(cleanRows);
            }
            layers=cleanLayers;
        }

        int widthX() {
            int max=0;
            for(var l:layers) for(var r:l) max=Math.max(max,r.length());
            return max;
        }

        int depthZ() {
            int max=0;
            for(var l:layers) max=Math.max(max,l.size());
            return max;
        }
    }

    String projectTitle="Find a peaceful inland meadow and build a real home";
    List<String> phases=new ArrayList<>(List.of(
        "Gather starter wood and craft basic tools",
        "Scout a flat, dry inland site away from ocean cliffs",
        "Ponder and design a cozy starter home with room for stations",
        "Gather materials and patiently build the home",
        "Establish a wheat farm and gear up with iron tools and armor"
    ));
    int phaseIndex=0;
    List<String> rules=new ArrayList<>(List.of(
        "Keep crafting tables, furnaces, and chests organized at home instead of scattering them everywhere.",
        "Save smelted iron ingots for an iron pickaxe and armor before extra gear.",
        "Avoid digging mines under oceans or flooded coastal cliffs."
    ));
    String reflection="";
    Tuning tuning=new Tuning();
    BuildBlueprint activeBuild;
    List<String> completedBuilds=new ArrayList<>();
    transient int lastPonderSec=-999;
    int ponderCount=0;
    boolean hasScoutedSite;
    int siteX, siteY, siteZ;

    private transient Path file;

    static Mindset load(Path path) {
        Mindset m=null;
        if(path!=null && Files.isRegularFile(path)) {
            try {
                m=JSON.fromJson(Files.readString(path),Mindset.class);
            } catch(Exception ex) {
                System.err.println("Mindset load failed, using defaults: "+ex.getMessage());
            }
        }
        if(m==null) m=new Mindset();
        m.file=path;
        m.lastPonderSec=-999;
        boolean hadBuild=m.activeBuild!=null;
        m.sanitize();
        if(hadBuild && m.activeBuild==null) m.save();
        return m;
    }

    void save() {
        if(file==null) return;
        sanitize();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file,JSON.toJson(this));
        } catch(IOException ex) {
            System.err.println("Mindset save failed: "+ex.getMessage());
        }
    }

    void sanitize() {
        if(projectTitle==null || projectTitle.isBlank()) projectTitle="Build a homestead and thrive";
        if(projectTitle.length()>72) projectTitle=projectTitle.substring(0,72).strip();
        if(phases==null) phases=new ArrayList<>();
        phases.removeIf(s->s==null || s.isBlank());
        if(phases.size()>6) phases=new ArrayList<>(phases.subList(0,6));
        if(phases.isEmpty()) phases.add(projectTitle);
        phaseIndex=Math.clamp(phaseIndex,0,phases.size()-1);
        if(rules==null) rules=new ArrayList<>();
        rules.removeIf(s->s==null || s.isBlank());
        if(rules.size()>5) rules=new ArrayList<>(rules.subList(0,5));
        if(reflection==null) reflection="";
        if(reflection.length()>220) reflection=reflection.substring(0,220).strip();
        if(tuning==null) tuning=new Tuning();
        tuning.clamp();
        if(completedBuilds==null) completedBuilds=new ArrayList<>();
        if(completedBuilds.size()>12) completedBuilds=new ArrayList<>(completedBuilds.subList(completedBuilds.size()-12,completedBuilds.size()));
        if(activeBuild!=null) {
            activeBuild.sanitize();
            if(!activeBuild.valid()) activeBuild=null;
        }
    }

    String currentPhase() {
        if(phases==null || phases.isEmpty()) return projectTitle;
        return phases.get(Math.clamp(phaseIndex,0,phases.size()-1));
    }

    /** Applies a Long Think update cleanly while preserving valid defaults. */
    void applyPonder(Mind.PonderResult res,int nowSec,int fallbackX,int fallbackY,int fallbackZ) {
        if(res==null) return;
        lastPonderSec=nowSec;
        ponderCount++;
        if(res.reflection()!=null && !res.reflection().isBlank()) reflection=res.reflection();
        if(res.projectTitle()!=null && !res.projectTitle().isBlank()) projectTitle=res.projectTitle();
        if(res.phases()!=null && !res.phases().isEmpty()) {
            phases=new ArrayList<>(res.phases());
            phaseIndex=Math.clamp(res.phaseIndex(),0,phases.size()-1);
        } else if(res.phaseIndex()>=0 && !phases.isEmpty()) {
            phaseIndex=Math.clamp(res.phaseIndex(),0,phases.size()-1);
        }
        if(res.rules()!=null && !res.rules().isEmpty()) {
            rules=new ArrayList<>(res.rules());
        }
        if(res.tuning()!=null) {
            var t=res.tuning();
            if(t.containsKey("homeFocus")) tuning.homeFocus=t.get("homeFocus");
            if(t.containsKey("buildFocus")) tuning.buildFocus=t.get("buildFocus");
            if(t.containsKey("mineFocus")) tuning.mineFocus=t.get("mineFocus");
            if(t.containsKey("farmFocus")) tuning.farmFocus=t.get("farmFocus");
            if(t.containsKey("exploreFocus")) tuning.exploreFocus=t.get("exploreFocus");
            if(t.containsKey("cautionBias")) tuning.cautionBias=t.get("cautionBias");
            if(t.containsKey("stationDiscipline")) tuning.stationDiscipline=t.get("stationDiscipline");
            if(t.containsKey("ponderIntervalSec")) tuning.ponderIntervalSec=t.get("ponderIntervalSec");
        }
        if(res.abandonBuild()) {
            activeBuild=null;
        }
        if(res.blueprint()!=null) {
            var bp=res.blueprint();
            bp.sanitize();
            // Never anchor a surface home underground in a mine! Wait for a scouted site or surface Y>=62.
            boolean validLocation=bp.hasAnchor || hasScoutedSite || !bp.isHome || fallbackY>=62;
            if(bp.valid() && validLocation) {
                if(!bp.hasAnchor) {
                    bp.anchorX=hasScoutedSite?siteX-(bp.widthX()/2):fallbackX-(bp.widthX()/2);
                    bp.anchorY=hasScoutedSite?siteY:fallbackY;
                    bp.anchorZ=hasScoutedSite?siteZ-(bp.depthZ()/2):fallbackZ-(bp.depthZ()/2);
                    bp.hasAnchor=true;
                }
                activeBuild=bp;
            } else {
                System.out.println(Mind.BOT_NAME+" LONG_THINK rejected blueprint '"+bp.name+"': w="+bp.widthX()+
                    " d="+bp.depthZ()+" layers="+bp.layers.size()+" isHome="+bp.isHome+" validLoc="+validLocation+
                    " palette="+bp.palette);
            }
        }
        sanitize();
        save();
    }

    /** Compact view injected into Fast State so tactical decisions stay aligned with Long Think. */
    Map<String,Object> toFastMap(Map<String,Object> buildProgress) {
        var m=new LinkedHashMap<String,Object>();
        m.put("project",projectTitle);
        m.put("phase",(phaseIndex+1)+"/"+phases.size()+": "+currentPhase());
        if(!rules.isEmpty()) m.put("rules",List.copyOf(rules));
        m.put("tuning",tuning.toMap());
        if(hasScoutedSite) m.put("chosenSite",siteX+","+siteY+","+siteZ);
        if(buildProgress!=null && !buildProgress.isEmpty()) m.put("activeBuild",buildProgress);
        if(!completedBuilds.isEmpty()) m.put("completedBuilds",List.copyOf(completedBuilds));
        return m;
    }

    /** Full view shown to Long Think so it can reflect on and edit its own plan, habits, tuning, and blueprint. */
    Map<String,Object> toLongThinkMap(Map<String,Object> buildProgress) {
        var m=new LinkedHashMap<String,Object>();
        m.put("projectTitle",projectTitle);
        m.put("phases",List.copyOf(phases));
        m.put("phaseIndex",phaseIndex);
        m.put("rules",List.copyOf(rules));
        m.put("tuning",tuning.toMap());
        m.put("lastReflection",reflection);
        m.put("ponderCount",ponderCount);
        if(hasScoutedSite) m.put("chosenSite",siteX+","+siteY+","+siteZ);
        if(buildProgress!=null && !buildProgress.isEmpty()) m.put("activeBuild",buildProgress);
        if(!completedBuilds.isEmpty()) m.put("completedBuilds",List.copyOf(completedBuilds));
        return m;
    }
}
