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

    /** One freeform 3D architectural primitive (fill, walls, hollow, clear, line, place) in relative [0..12, 0..9, 0..12] coords. */
    static final class BuildOp {
        String op="";     // "fill" | "walls" | "hollow" | "clear" | "line" | "place"
        String block="";  // e.g. "cobblestone", "birch_planks", "oak_door", "torch", "furnace", "chest", "glass"
        List<Integer> from;
        List<Integer> to;
        List<Integer> at;
    }

    /**
     * Freeform LLM-authored 3D voxel blueprint:
     * Supports EITHER composable 3D ops (fill/walls/hollow/clear/line/place — super reliable for 4B-8B models!)
     * OR explicit palette + Y-layers. Ops are rasterized cleanly into palette + layers inside sanitize().
     */
    static final class BuildBlueprint {
        String name="Custom Build";
        int anchorX, anchorY, anchorZ;
        boolean hasAnchor;
        boolean isHome;
        int obstacleStreak;
        String lastObstacle="";
        List<BuildOp> ops=new ArrayList<>();
        Map<String,String> palette=new LinkedHashMap<>();
        List<List<String>> layers=new ArrayList<>();

        static final int MAX_XZ=13;
        static final int MAX_Y=10;

        boolean recordObstacle(String reason) {
            String r=(reason==null || reason.isBlank())?"blocked":reason.strip();
            if(r.equals(lastObstacle)) obstacleStreak++;
            else { lastObstacle=r; obstacleStreak=1; }
            return obstacleStreak>=3;
        }

        void clearObstacle() {
            obstacleStreak=0;
            lastObstacle="";
        }

        private static final List<String> WOOD_SUFFIXES=List.of(
            "_fence_gate","_planks","_fence","_door","_stairs","_slab","_log");

        /** Extracts the wood family prefix (e.g. "acacia" from "acacia_log" or "acacia_planks"), or "" if not a wood family block. */
        static String woodFamilyPrefix(String rawPath) {
            if(rawPath==null || rawPath.isBlank()) return "";
            String path=rawPath.contains(":")?rawPath.substring(rawPath.indexOf(':')+1):rawPath;
            for(String suf:WOOD_SUFFIXES) {
                if(path.endsWith(suf) && path.length()>suf.length()) {
                    return path.substring(0,path.length()-suf.length());
                }
            }
            return "";
        }

        /** Reconciles a blueprint wood block ID to the player's carried wood family (e.g. birch_fence + acacia -> acacia_fence). */
        static String reconcileWoodBlockId(String rawPath,String carriedWoodPrefix) {
            if(rawPath==null || rawPath.isBlank() || carriedWoodPrefix==null || carriedWoodPrefix.isBlank()) return rawPath;
            int colon=rawPath.indexOf(':');
            String ns=colon>=0?rawPath.substring(0,colon+1):"";
            String path=colon>=0?rawPath.substring(colon+1):rawPath;
            for(String suf:WOOD_SUFFIXES) {
                if(path.endsWith(suf) && path.length()>suf.length()) {
                    return ns+carriedWoodPrefix+suf;
                }
            }
            return rawPath;
        }

        private static boolean isStationBlockId(String rawId) {
            if(rawId==null) return false;
            String path=rawId.contains(":")?rawId.substring(rawId.indexOf(':')+1):rawId;
            return switch(path) {
                case "crafting_table","furnace","blast_furnace","smoker","chest","trapped_chest","barrel","composter" -> true;
                default -> false;
            };
        }

        /** True for natural/unobtainable survival blocks (grass_block, farmland, water, ores, bedrock) that must never be required in blueprints. */
        static boolean isUnobtainableBlock(String rawId) {
            if(rawId==null || rawId.isBlank()) return false;
            String id=rawId.toLowerCase(Locale.ROOT).strip();
            int colon=id.indexOf(':');
            String path=colon>=0?id.substring(colon+1):id;
            if(path.endsWith("_ore")) return true;
            return switch(path) {
                case "grass_block","mycelium","podzol","dirt_path","grass_path","farmland",
                     "bedrock","barrier","spawner","trial_spawner","water","lava",
                     "ice","packed_ice","blue_ice","snow","tall_grass","short_grass",
                     "grass","fern","large_fern","seagrass","kelp","leaves" -> true;
                default -> false;
            };
        }

        private static boolean isFenceOrWallBlock(String rawId) {
            if(rawId==null) return false;
            String path=rawId.contains(":")?rawId.substring(rawId.indexOf(':')+1):rawId;
            return path.endsWith("_fence") || path.endsWith("_wall") || "fence".equals(path);
        }

        private static boolean isGateOrDoorBlock(String rawId) {
            if(rawId==null) return false;
            String path=rawId.contains(":")?rawId.substring(rawId.indexOf(':')+1):rawId;
            return path.endsWith("_fence_gate") || path.endsWith("_door") || "fence_gate".equals(path) || "door".equals(path);
        }

        boolean valid() { return validationIssue().isEmpty(); }

        String validationIssue() {
            if(layers==null || layers.isEmpty() || layers.size()>MAX_Y) return "Use 1 to "+MAX_Y+" layers.";
            if(palette==null || palette.isEmpty()) return "Define a palette or supply valid operations.";
            int w=widthX(), d=depthZ();
            // Reject degenerate 1-block-thin lines; homes need a real walkable interior footprint!
            if(w<3 || d<3) return "Use at least three cells on each side.";
            if(isHome && (w<4 || d<4 || layers.size()<3)) return "Homes need at least a 4 by 4 footprint and three layers.";
            int solidCells=0, layer0Solid=0, interiorAir=0, fenceCells=0, gateCells=0;
            var usedKeys=new HashSet<String>();
            boolean perimeterGateAtY0=false, gateHeadroomClear=true, hasInteriorStation=false;
            boolean[][][] solidGrid=new boolean[layers.size()][d][w];
            for(int y=0;y<layers.size();y++) {
                var layer=layers.get(y);
                if(layer==null || layer.isEmpty() || layer.size()>MAX_XZ) return "Give each layer 1 to "+MAX_XZ+" rows.";
                int ld=layer.size();
                int layerSolid=0;
                boolean hasVerticalSupport=y==0;
                for(int z=0;z<ld;z++) {
                    String row=layer.get(z);
                    if(row==null || row.length()>MAX_XZ) return "Use rows up to "+MAX_XZ+" cells wide.";
                    int lw=row.length();
                    for(int x=0;x<lw;x++) {
                        char ch=row.charAt(x);
                        if(ch==' ') continue;
                        if(ch=='.') { interiorAir++; continue; }
                        String key=String.valueOf(ch);
                        String blockId=palette.get(key);
                        if(blockId==null || blockId.isBlank()) return "Define palette key "+key+".";
                        if("air".equalsIgnoreCase(blockId)) { interiorAir++; continue; }
                        if(isUnobtainableBlock(blockId)) return "Replace unobtainable "+blockId+".";
                        usedKeys.add(key);
                        solidCells++;
                        layerSolid++;
                        if(y==0) layer0Solid++;
                        if(z<d && x<w) {
                            solidGrid[y][z][x]=true;
                            if(y>0 && solidGrid[y-1][z][x]) hasVerticalSupport=true;
                        }
                        if(isFenceOrWallBlock(blockId)) fenceCells++;
                        if(isStationBlockId(blockId)) hasInteriorStation=true;
                        if(isGateOrDoorBlock(blockId)) {
                            gateCells++;
                            boolean perim=(z==0 || z==ld-1 || x==0 || x==lw-1);
                            if(perim && y==0) {
                                perimeterGateAtY0=true;
                                // Verify clear headroom directly above a ground-level fence gate (cows are 1.4 blocks tall!).
                                if(layers.size()>1 && z<layers.get(1).size() && x<layers.get(1).get(z).length()) {
                                    char above=layers.get(1).get(z).charAt(x);
                                    if(!isPassableOrDoor(above)) gateHeadroomClear=false;
                                }
                            }
                        }
                    }
                }
                // Reject disconnected floating upper layers that have no block resting on layer y-1!
                if(layerSolid>0 && !hasVerticalSupport) return "Support layer "+y+" from below.";
            }
            // Ground-contact invariant: every blueprint MUST have real blocks on layer 0 (never float at [0,1,0]!).
            if(layer0Solid==0) return "Place supporting blocks at y=0.";
            // Reject blueprints with unused declared non-air palette entries (e.g. a gate overwritten by a walls op or never placed!).
            for(var e:palette.entrySet()) {
                String k=e.getKey(), v=e.getValue();
                if(".".equals(k) || " ".equals(k) || v==null || v.isBlank() || "air".equalsIgnoreCase(v)) continue;
                if(isUnobtainableBlock(v)) return "Replace unobtainable "+v+".";
                if(!usedKeys.contains(k)) return "Unused or overwritten "+v+". Remove it or place it after walls and hollow operations.";
            }
            if(isHome && (interiorAir<4 || !hasAccessibleEntrance())) return "Leave interior space and a two-block-high entrance.";
            // General pasture/pen/ranch validation against real livestock enclosure success criteria (no fixed templates!):
            // Applies to ANY non-home pasture/pen/ranch build OR fenced enclosure — must have ground-contact fences,
            // a ground-level perimeter gate with clear headroom above it, walkable interior air, no solid floor slab, and no station clutter!
            boolean isRanchEnclosure=!isHome && (PastureRules.isRanchProjectText(name) ||
                (fenceCells>0 && (fenceCells+gateCells)*2>=solidCells));
            if(isRanchEnclosure) {
                if(layers.size()>2) return "Pen has "+layers.size()+" layers. Use one ground fence layer with open air above.";
                if(fenceCells<8 || (fenceCells+gateCells)*2<solidCells) return "Use at least eight perimeter fences or walls and keep the enclosure mostly fencing.";
                if(!perimeterGateAtY0 || !gateHeadroomClear) return "Place a perimeter gate at y=0 after the walls. Leave the block above it clear.";
                if(interiorAir<4 || hasInteriorStation) return "Leave interior air and keep workstations outside the pen.";
                if(layers.size()==2) {
                    // Reject a solid full-area floor layer underneath a fence pen (e.g. covering a whole pasture with dirt/planks).
                    var l0=layers.get(0);
                    int l0InteriorSolid=0, l0InteriorTotal=0;
                    for(int z=1;z<l0.size()-1;z++) {
                        String row=l0.get(z);
                        for(int x=1;x<row.length()-1;x++) {
                            l0InteriorTotal++;
                            char ch=row.charAt(x);
                            if(ch!=' ' && ch!='.' && !"air".equalsIgnoreCase(palette.getOrDefault(String.valueOf(ch),"")))
                                l0InteriorSolid++;
                        }
                    }
                    if(l0InteriorTotal>=4 && l0InteriorSolid*2>=l0InteriorTotal) return "Leave the natural pasture floor uncovered.";
                }
            }
            return solidCells>=8 && solidCells<=650?"":"Use 8 to 650 solid blocks.";
        }

        /** Verifies a home blueprint has at least one 2-tall doorway/opening (air or *_door) on the perimeter of dy=1..2. */
        boolean hasAccessibleEntrance() {
            if(layers==null || layers.size()<3) return false;
            var l1=layers.get(1);
            var l2=layers.get(2);
            int d=Math.min(l1.size(),l2.size());
            if(d<3) return false;
            for(int z=0;z<d;z++) {
                String r1=l1.get(z), r2=l2.get(z);
                int w=Math.min(r1.length(),r2.length());
                for(int x=0;x<w;x++) {
                    boolean perimeter=(z==0 || z==d-1 || x==0 || x==w-1);
                    if(!perimeter) continue;
                    if(isPassableOrDoor(r1.charAt(x)) && isPassableOrDoor(r2.charAt(x))) return true;
                }
            }
            return false;
        }

        private boolean isPassableOrDoor(char ch) {
            if(ch=='.' || ch==' ') return true;
            String id=palette!=null?palette.get(String.valueOf(ch)):null;
            return id!=null && ("air".equalsIgnoreCase(id) || id.endsWith("_door") || "door".equalsIgnoreCase(id));
        }

        void sanitize() {
            if(name==null || name.isBlank()) name="Custom Build";
            if(name.length()>48) name=name.substring(0,48).strip();
            if(ops!=null && !ops.isEmpty() && (layers==null || layers.isEmpty() || widthX()<3 || depthZ()<3)) {
                compileOpsToLayers();
            }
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
            // Unplaced designs use relative coordinates. Discard unused vertical padding
            // only if the translated structure passes every ordinary validity check.
            if(!hasAnchor && layers.size()>1 && !valid()) {
                int bottom=0, top=layers.size();
                while(bottom<top && emptyPlane(layers.get(bottom))) bottom++;
                while(top>bottom && layers.get(top-1).stream().allMatch(String::isBlank)) top--;
                if(bottom<top && (bottom>0 || top<layers.size())) {
                    layers=new ArrayList<>(cleanLayers.subList(bottom,top));
                    if(!valid()) layers=cleanLayers;
                }
            }
        }

        // A multi-storey proposal may already contain a complete enclosure. Extract a
        // single authored plane, never infer missing fences or invent a gate.
        BuildBlueprint enclosurePhase() {
            if(hasAnchor || isHome || !PastureRules.isRanchProjectText(name)) return null;
            int w=widthX(),d=depthZ();
            if(w<3 || d<3 || w>MAX_XZ || d>MAX_XZ) return null;
            for(var plane:layers) {
                var phase=new BuildBlueprint();
                phase.name=name;
                phase.isHome=false;
                phase.palette.put(".","air");
                var grid=new PastureRules.Cell[w][d];
                var rows=new ArrayList<String>();
                int gates=0;
                for(int z=0;z<d;z++) {
                    var line=z<plane.size()?plane.get(z):"";
                    var out=new StringBuilder();
                    for(int x=0;x<w;x++) {
                        char key=x<line.length()?line.charAt(x):' ';
                        String id=palette.get(String.valueOf(key));
                        boolean gate=id!=null && (id.equals("fence_gate") || id.endsWith("_fence_gate"));
                        boolean wall=id!=null && (id.equals("fence") || id.endsWith("_fence"));
                        if(gate) gates++;
                        grid[x][z]=gate?PastureRules.Cell.GATE:wall?PastureRules.Cell.WALL:PastureRules.Cell.FLOOR;
                        if(gate || wall) phase.palette.put(String.valueOf(key),id);
                        out.append(gate || wall?key:'.');
                    }
                    rows.add(out.toString());
                }
                if(gates==0) continue;
                phase.layers.add(rows);
                if(!phase.valid()) continue;
                for(int x=1;x<w-1;x++) for(int z=1;z<d-1;z++) {
                    if(grid[x][z]!=PastureRules.Cell.FLOOR) continue;
                    var pen=PastureRules.verifyEnclosure(grid,x,z);
                    if(pen.valid() && pen.gateCount()==gates) return phase;
                }
            }
            return null;
        }

        private boolean emptyPlane(List<String> plane) {
            for(String row:plane) for(int i=0;i<row.length();i++) {
                char token=row.charAt(i);
                if(token!=' ' && token!='.' && !"air".equals(palette.get(String.valueOf(token)))) return false;
            }
            return true;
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

        private static int coord(List<Integer> v,int idx,int max) {
            if(v==null || idx>=v.size() || v.get(idx)==null) return 0;
            return Math.clamp(v.get(idx),0,max);
        }

        /** Rasterizes composable freeform 3D ops (fill/walls/hollow/clear/line/place) into palette + Y-layers. */
        void compileOpsToLayers() {
            int maxX=0, maxY=0, maxZ=0;
            for(var op:ops) {
                if(op==null || op.op==null) continue;
                var a=op.at!=null?op.at:op.from;
                var b=op.to!=null?op.to:a;
                if(a==null) continue;
                maxX=Math.max(maxX,Math.max(coord(a,0,MAX_XZ-1),coord(b,0,MAX_XZ-1)));
                maxY=Math.max(maxY,Math.max(coord(a,1,MAX_Y-1),coord(b,1,MAX_Y-1)));
                maxZ=Math.max(maxZ,Math.max(coord(a,2,MAX_XZ-1),coord(b,2,MAX_XZ-1)));
            }
            int w=maxX+1, h=maxY+1, d=maxZ+1;
            if(w<1 || h<1 || d<1) return;
            char[][][] grid=new char[h][d][w];
            for(int y=0;y<h;y++) for(int z=0;z<d;z++) Arrays.fill(grid[y][z],' ');

            var blockToChar=new LinkedHashMap<String,Character>();
            var pal=new LinkedHashMap<String,String>();
            pal.put(".","air");
            String tokens="ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
            int nextTok=0;

            for(var op:ops) {
                if(op==null || op.op==null) continue;
                String kind=op.op.toLowerCase(Locale.ROOT).strip();
                String rawBlock=op.block==null?"":op.block.toLowerCase(Locale.ROOT).strip().replace(' ','_');
                char ch;
                if("clear".equals(kind) || "air".equals(rawBlock)) {
                    ch='.';
                } else {
                    if(rawBlock.isEmpty()) continue;
                    Character existing=blockToChar.get(rawBlock);
                    if(existing==null) {
                        if(nextTok>=tokens.length()) continue;
                        existing=tokens.charAt(nextTok++);
                        blockToChar.put(rawBlock,existing);
                        pal.put(String.valueOf(existing),rawBlock);
                    }
                    ch=existing;
                }
                var p1=op.at!=null?op.at:op.from;
                var p2=op.to!=null?op.to:p1;
                if(p1==null) continue;
                int x1=Math.min(coord(p1,0,w-1),coord(p2,0,w-1)), x2=Math.max(coord(p1,0,w-1),coord(p2,0,w-1));
                int y1=Math.min(coord(p1,1,h-1),coord(p2,1,h-1)), y2=Math.max(coord(p1,1,h-1),coord(p2,1,h-1));
                int z1=Math.min(coord(p1,2,d-1),coord(p2,2,d-1)), z2=Math.max(coord(p1,2,d-1),coord(p2,2,d-1));

                if("place".equals(kind)) {
                    grid[y1][z1][x1]=ch;
                } else if("walls".equals(kind)) {
                    for(int y=y1;y<=y2;y++) for(int z=z1;z<=z2;z++) for(int x=x1;x<=x2;x++) {
                        boolean edge=(x==x1 || x==x2 || z==z1 || z==z2);
                        grid[y][z][x]=edge?ch:'.';
                    }
                } else if("hollow".equals(kind)) {
                    for(int y=y1;y<=y2;y++) for(int z=z1;z<=z2;z++) for(int x=x1;x<=x2;x++) {
                        boolean shell=(x==x1 || x==x2 || z==z1 || z==z2 || y==y1 || y==y2);
                        grid[y][z][x]=shell?ch:'.';
                    }
                } else if("line".equals(kind)) {
                    int steps=Math.max(1,Math.max(Math.abs(x2-x1),Math.max(Math.abs(y2-y1),Math.abs(z2-z1))));
                    int sx1=coord(p1,0,w-1), sy1=coord(p1,1,h-1), sz1=coord(p1,2,d-1);
                    int sx2=coord(p2,0,w-1), sy2=coord(p2,1,h-1), sz2=coord(p2,2,d-1);
                    for(int i=0;i<=steps;i++) {
                        int x=(int)Math.round(sx1+(sx2-sx1)*(i/(double)steps));
                        int y=(int)Math.round(sy1+(sy2-sy1)*(i/(double)steps));
                        int z=(int)Math.round(sz1+(sz2-sz1)*(i/(double)steps));
                        grid[y][z][x]=ch;
                    }
                } else { // "fill" or "clear"
                    for(int y=y1;y<=y2;y++) for(int z=z1;z<=z2;z++) for(int x=x1;x<=x2;x++) grid[y][z][x]=ch;
                }
            }

            var outLayers=new ArrayList<List<String>>();
            for(int y=0;y<h;y++) {
                var rows=new ArrayList<String>();
                for(int z=0;z<d;z++) rows.add(new String(grid[y][z]));
                outLayers.add(rows);
            }
            this.palette=pal;
            this.layers=outLayers;
            // For isHome ops designs with >=4 layers, if the top layer was left open-air (e.g. fill floor + walls without roof fill),
            // cap the interior roof cleanly with the primary wall material so the home is genuinely weatherproof!
            if(isHome && w>=4 && d>=4 && h>=4) {
                int topY=h-1, interiorCells=0, openTop=0;
                for(int z=1;z<d-1;z++) for(int x=1;x<w-1;x++) {
                    interiorCells++;
                    char c=grid[topY][z][x];
                    if(c==' ' || c=='.') openTop++;
                }
                if(interiorCells>0 && openTop*2>interiorCells) {
                    char roofChar=0;
                    var freq=new LinkedHashMap<Character,Integer>();
                    for(int y=0;y<h;y++) for(int z=0;z<d;z++) for(int x=0;x<w;x++) {
                        char c=grid[y][z][x];
                        if(c==' ' || c=='.') continue;
                        String id=pal.get(String.valueOf(c));
                        if(id!=null && !id.equals("air") && !id.endsWith("_door") && !id.equals("torch") &&
                           !id.equals("furnace") && !id.equals("chest") && !id.equals("crafting_table") && !id.endsWith("_bed")) {
                            freq.merge(c,1,Integer::sum);
                        }
                    }
                    int bestFreq=0;
                    for(var e:freq.entrySet()) {
                        if(e.getValue()>bestFreq) { bestFreq=e.getValue(); roofChar=e.getKey(); }
                    }
                    if(roofChar!=0) {
                        for(int z=0;z<d;z++) {
                            for(int x=0;x<w;x++) {
                                if(grid[topY][z][x]==' ' || grid[topY][z][x]=='.') grid[topY][z][x]=roofChar;
                            }
                            outLayers.get(topY).set(z,new String(grid[topY][z]));
                        }
                    }
                }
            }
            // If an enclosed room (w>=4, d>=4, h>=4 with interior air) was designed without a doorway, carve a clean 2-tall entrance on the front wall!
            if(w>=4 && d>=4 && h>=4 && !hasAccessibleEntrance()) {
                int doorX=w/2;
                grid[1][0][doorX]='.';
                grid[2][0][doorX]='.';
                outLayers.get(1).set(0,new String(grid[1][0]));
                outLayers.get(2).set(0,new String(grid[2][0]));
            }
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
    String persona="A curious, creative pioneer learning this land — appreciating cozy timber-and-stone craftsmanship, scenic views, and the thrill of exploring the unknown.";
    List<String> dreams=new ArrayList<>(List.of(
        "Turn this hillside into a real, lived-in homestead with a warm house, riverside farm, and lookout tower",
        "Venture into deep caverns for iron and diamonds and forge gear I'm proud of",
        "Build something memorable to show rxdr when they visit"
    ));
    List<String> curiosities=new ArrayList<>(List.of(
        "What lies beyond the ridge and across the river?",
        "Where do herds of sheep and cows graze in the nearby valleys?"
    ));
    String socialNote="Hope rxdr visits soon so I can share stories from the valley and show what I've been building.";
    List<String> diary=new ArrayList<>();
    Tuning tuning=new Tuning();
    MotivationState motivation=new MotivationState();
    BuildBlueprint activeBuild;
    String designFeedback="";
    List<String> completedBuilds=new ArrayList<>();
    transient int lastPonderSec=-999;
    int ponderCount=0;
    int rulesUpdatedPonder=0;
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
        if(reflection.length()>520) reflection=reflection.substring(0,520).strip();
        if(persona==null || persona.isBlank()) persona="A curious, creative player exploring this world and shaping a place to call home.";
        if(persona.length()>240) persona=persona.substring(0,240).strip();
        if(dreams==null) dreams=new ArrayList<>();
        dreams.removeIf(s->s==null || s.isBlank());
        if(dreams.size()>3) dreams=new ArrayList<>(dreams.subList(0,3));
        if(curiosities==null) curiosities=new ArrayList<>();
        curiosities.removeIf(s->s==null || s.isBlank());
        if(curiosities.size()>3) curiosities=new ArrayList<>(curiosities.subList(0,3));
        if(socialNote==null) socialNote="";
        if(socialNote.length()>200) socialNote=socialNote.substring(0,200).strip();
        if(diary==null) diary=new ArrayList<>();
        diary.removeIf(s->s==null || s.isBlank());
        // Deduplicate pre-existing repetitive diary entries on load/save so Ponder doesn't echo stale prose!
        var dedupDiary=new ArrayList<String>();
        for(String entry:diary) {
            boolean dup=false;
            for(String kept:dedupDiary) {
                if(Mind.similar(kept,entry,0.35)) { dup=true; break; }
            }
            if(!dup) dedupDiary.add(entry);
        }
        diary=dedupDiary;
        if(diary.size()>6) diary=new ArrayList<>(diary.subList(diary.size()-6,diary.size()));
        if(tuning==null) tuning=new Tuning();
        tuning.clamp();
        if(motivation==null) motivation=new MotivationState();
        motivation.sanitize();
        if(completedBuilds==null) completedBuilds=new ArrayList<>();
        if(completedBuilds.size()>12) completedBuilds=new ArrayList<>(completedBuilds.subList(completedBuilds.size()-12,completedBuilds.size()));
        if(activeBuild!=null) {
            activeBuild.sanitize();
            boolean undergroundOutdoor=activeBuild.hasAnchor && activeBuild.anchorY<58 &&
                (activeBuild.isHome || PastureRules.isRanchProjectText(activeBuild.name));
            if(!activeBuild.valid() || undergroundOutdoor || activeBuild.obstacleStreak>=3) {
                activeBuild=null;
                if(motivation!=null && motivation.activeAspiration!=null &&
                   "build_complete".equals(motivation.activeAspiration.metricId) &&
                   motivation.activeAspiration.highestObserved<=0) {
                    motivation.activeAspiration=null;
                }
            }
        }
    }

    String currentPhase() {
        if(phases==null || phases.isEmpty()) return projectTitle;
        return phases.get(Math.clamp(phaseIndex,0,phases.size()-1));
    }

    /** Applies a Long Think update cleanly while preserving valid defaults. */
    void applyPonder(Mind.PonderResult res,int nowSec,int fallbackX,int fallbackY,int fallbackZ) {
        applyPonder(res,nowSec,fallbackX,fallbackY,fallbackZ,List.of(),0L);
    }

    void applyPonder(Mind.PonderResult res,int nowSec,int fallbackX,int fallbackY,int fallbackZ,
                     List<MotivationState.Candidate> aspirationCandidates,long eventSeq) {
        if(res==null) return;
        lastPonderSec=nowSec;
        ponderCount++;
        if(res.reflection()!=null && !res.reflection().isBlank()) {
            reflection=res.reflection();
            if(diary==null) diary=new ArrayList<>();
            boolean dup=false;
            for(var old:diary) {
                if(Mind.similar(old,reflection,0.35)) { dup=true; break; }
            }
            if(!dup) diary.add(reflection);
        }
        if(res.persona()!=null && !res.persona().isBlank()) persona=res.persona();
        if(res.dreams()!=null && !res.dreams().isEmpty()) dreams=new ArrayList<>(res.dreams());
        if(res.curiosities()!=null && !res.curiosities().isEmpty()) curiosities=new ArrayList<>(res.curiosities());
        if(res.socialNote()!=null && !res.socialNote().isBlank()) socialNote=res.socialNote();
        if(res.projectTitle()!=null && !res.projectTitle().isBlank()) projectTitle=res.projectTitle();
        if(res.phases()!=null && !res.phases().isEmpty()) {
            phases=new ArrayList<>(res.phases());
            phaseIndex=Math.clamp(res.phaseIndex(),0,phases.size()-1);
        } else if(res.phaseIndex()>=0 && !phases.isEmpty()) {
            phaseIndex=Math.clamp(res.phaseIndex(),0,phases.size()-1);
        }
        if(res.rules()!=null && !res.rules().isEmpty()) {
            var nextRules=new ArrayList<>(res.rules());
            if(!nextRules.equals(rules)) {
                rules=nextRules;
                rulesUpdatedPonder=ponderCount;
            } else if(ponderCount-rulesUpdatedPonder>=10 && !rules.isEmpty()) {
                rules.removeFirst();
                rulesUpdatedPonder=ponderCount;
            }
        } else if(ponderCount-rulesUpdatedPonder>=10 && !rules.isEmpty()) {
            rules.removeFirst();
            rulesUpdatedPonder=ponderCount;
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
            boolean distantActive=activeBuild!=null && activeBuild.hasAnchor &&
                ((long)(fallbackX-activeBuild.anchorX)*(fallbackX-activeBuild.anchorX)+
                 (long)(fallbackZ-activeBuild.anchorZ)*(fallbackZ-activeBuild.anchorZ))>100L*100L;
            boolean localRanchPen=!res.blueprint().isHome && PastureRules.isRanchProjectText(res.blueprint().name);
            if(activeBuild!=null && activeBuild.valid() && !(localRanchPen && distantActive)) {
                // Keep nearby/in-progress build intact unless Long Think explicitly requested abandonBuild=true!
                System.out.println(Mind.BOT_NAME+" LONG_THINK kept existing activeBuild '"+activeBuild.name+
                    "' (ignoring unsolicited replacement '"+res.blueprint().name+"'; set abandonBuild=true to scrap)");
            } else {
                var bp=res.blueprint();
                bp.sanitize();
                // Never anchor a surface home or outdoor pasture/ranch pen underground in a cave! Wait for a scouted site or surface Y>=58.
                boolean outdoorOrHome=bp.isHome || PastureRules.isRanchProjectText(bp.name);
                boolean validLocation=bp.hasAnchor
                    ? (!outdoorOrHome || bp.anchorY>=58)
                    : (!outdoorOrHome || (hasScoutedSite && bp.isHome && siteY>=58) || fallbackY>=58);
                if(validLocation && !bp.valid()) {
                    var phase=bp.enclosurePhase();
                    if(phase!=null) {
                        bp=phase;
                        System.out.println("ARCHITECT selected verified enclosure layer from "+bp.name);
                    }
                }
                String issue=bp.validationIssue();
                if(issue.isEmpty() && validLocation) {
                    designFeedback="";
                    if(!bp.hasAnchor) {
                        // Non-home builds (cow pens/pastures, outposts, bridges) anchor right where Alden is (near farm/cows!),
                        // NOT 200 blocks back at an old base site!
                        boolean useScoutedSite=hasScoutedSite && bp.isHome && !PastureRules.isRanchProjectText(bp.name);
                        bp.anchorX=(useScoutedSite?siteX:fallbackX)-(bp.widthX()/2);
                        bp.anchorY=useScoutedSite?siteY:fallbackY;
                        bp.anchorZ=(useScoutedSite?siteZ:fallbackZ)-(bp.depthZ()/2);
                        bp.hasAnchor=true;
                    }
                    activeBuild=bp;
                } else {
                    designFeedback="Rejected "+bp.name+". "+(issue.isEmpty()?
                        "Choose a surface site before proposing this outdoor build again.":issue);
                    System.out.println(Mind.BOT_NAME+" LONG_THINK rejected blueprint '"+bp.name+"': w="+bp.widthX()+
                        " d="+bp.depthZ()+" layers="+bp.layers.size()+" isHome="+bp.isHome+" validLoc="+validLocation+
                        " palette="+bp.palette);
                }
            }
        }
        if(res.aspiration()!=null && motivation!=null) {
            boolean accepted=motivation.proposeAspiration(res.aspiration().metricId(),res.aspiration().want(),
                res.aspiration().why(),aspirationCandidates,ponderCount,eventSeq);
            if(accepted) {
                System.out.println(Mind.BOT_NAME+" ASPIRATION selected metric="+res.aspiration().metricId()+
                    " want=["+res.aspiration().want()+"]");
            } else {
                System.out.println(Mind.BOT_NAME+" ASPIRATION rejected metric="+res.aspiration().metricId()+
                    " (ineligible/already-met/unknown)");
            }
        }
        sanitize();
        save();
    }

    /** Compact view injected into Fast State so tactical decisions carry Alden's voice, dreams, and plan. */
    Map<String,Object> toFastMap(Map<String,Object> buildProgress) {
        var m=new LinkedHashMap<String,Object>();
        if(persona!=null && !persona.isBlank()) m.put("persona",persona);
        if(dreams!=null && !dreams.isEmpty()) m.put("dream",dreams.get(0));
        if(curiosities!=null && !curiosities.isEmpty()) m.put("curiosity",curiosities.get(0));
        m.put("project",projectTitle);
        m.put("phase",(phaseIndex+1)+"/"+phases.size()+": "+currentPhase());
        if(!rules.isEmpty()) m.put("rules",List.copyOf(rules));
        m.put("tuning",tuning.toMap());
        if(hasScoutedSite) m.put("chosenSite",siteX+","+siteY+","+siteZ);
        if(buildProgress!=null && !buildProgress.isEmpty()) m.put("activeBuild",buildProgress);
        if(!completedBuilds.isEmpty()) m.put("completedBuilds",List.copyOf(completedBuilds));
        return m;
    }

    /** Full inner world + plan shown to Long Think so Alden can genuinely evolve as a person & player. */
    Map<String,Object> toLongThinkMap(Map<String,Object> buildProgress) {
        var m=new LinkedHashMap<String,Object>();
        if(persona!=null && !persona.isBlank()) m.put("persona",persona);
        if(dreams!=null && !dreams.isEmpty()) m.put("dreams",List.copyOf(dreams));
        if(curiosities!=null && !curiosities.isEmpty()) m.put("curiosities",List.copyOf(curiosities));
        if(socialNote!=null && !socialNote.isBlank()) m.put("socialNote",socialNote);
        if(diary!=null && !diary.isEmpty()) m.put("recentDiary",List.copyOf(diary.subList(Math.max(0,diary.size()-3),diary.size())));
        m.put("projectTitle",projectTitle);
        m.put("phases",List.copyOf(phases));
        m.put("phaseIndex",phaseIndex);
        m.put("rules",List.copyOf(rules));
        m.put("tuning",tuning.toMap());
        if(designFeedback!=null && !designFeedback.isBlank()) m.put("designFeedback",designFeedback);
        m.put("lastReflection",reflection);
        m.put("ponderCount",ponderCount);
        if(hasScoutedSite) m.put("chosenSite",siteX+","+siteY+","+siteZ);
        if(buildProgress!=null && !buildProgress.isEmpty()) m.put("activeBuild",buildProgress);
        if(!completedBuilds.isEmpty()) m.put("completedBuilds",List.copyOf(completedBuilds));
        return m;
    }
}
