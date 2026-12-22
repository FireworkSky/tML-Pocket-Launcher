package app.com.tmlpocket.feature.launcher.ui;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Whole-label and tooltip grammar only. Unrecognized clauses go to HY-MT intact. */
final class WorkshopTerraria {
    private static final Pattern BOSS = Pattern.compile("(?i)(?<![a-z])boss(?:es)?(?![a-z])");
    private static final Pattern WRONG_BOSS = Pattern.compile(WorkshopLexicon.get("terraria.wrongBossPattern"));
    private static final Pattern FABLES = Pattern.compile("(?i)\\bcalamity[ :：-]*fables\\b");
    private static final Pattern FABLE_ALIAS = Pattern.compile("\\bFables\\b");
    private static final Pattern FABLE_RESULT = Pattern.compile(WorkshopLexicon.get("terraria.fablesPattern"));
    private static final Pattern SUFFIX = Pattern.compile("(?i)^(.+?)[ :–—-]+(music|music pack|soundtrack|ost|resource pack|texture pack|chinese translation|chinese localization|translation|add-on|compatibility|config|wiki|mod)$");
    private static final Pattern DEPENDENCY = Pattern.compile("(?i)^(?:(?:this |the )?mod )?(requires?|depends on|compatible with|incompatible with|supports?|not compatible with|works with|requires?:) +(.+?)[.!]?$");
    private static final Pattern CLASS = Pattern.compile("(?i)^(melee|ranged|magic|summon|rogue|throwing|minion|sentry) (critical strike chance|critical hit chance|crit chance|crit damage|attack speed|damage|knockback)$");
    private static final Pattern MODIFIER = Pattern.compile("(?i)^(.+) (multiplier|bonus|modifier|scaling|cap)$");
    private static final Pattern OPTION = Pattern.compile("(?i)^(enable|disable|show|hide|toggle) (.+)$");
    private static final String NUMBER="([+-]?\\d+(?:[.,]\\d+)?%?)";
    private static final Pattern STAT = Pattern.compile("(?i)^"+NUMBER+" +(increased |reduced |decreased )?([a-z -]+?)[.]?$");
    private static final Pattern CHANGE = Pattern.compile("(?i)^(increases?|reduces?|decreases?|boosts?) (?:your )?([a-z -]+) by "+NUMBER+"[.]?$");
    private static final Pattern COUNTS = Pattern.compile("(?i)^(?:this mod|the mod|it) (?:currently |now )?adds (.+?)[.!]?$");
    private static final Pattern ITEM = Pattern.compile("(?i)^(\\d+) (new )?(weapons?|boss(?:es)?|biomes?|enemies|enemy|items?|accessories|accessory|armor sets?|npcs?|pets?|mounts?|events?|recipes?|buffs?|debuffs?|projectiles?)$");
    private static final Pattern DELIM = Pattern.compile("(?i), +(?:and +)?| +and +");
    private static final Pattern DROP = Pattern.compile("(?i)^(?:the )?(.+?) drops? (?:a |an )?(new )?(weapon|item|accessory|treasure bag|pet|mount)(?: in (hardmode|expert mode|master mode))?[.]?$");
    private static final Pattern UNLOCK = Pattern.compile("(?i)^defeat (?:the )?(.+?) to (enter|unlock) (.+?)[.!]?$");
    private static final Pattern BERSERK = Pattern.compile("(?i)^(?:the )?(.+?) (?:becomes? enraged|enrages?) (outside|in) (?:of )?(?:the )?(.+?)[.]?$");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z])(?=[A-Z])");
    private static final Pattern SPACES = Pattern.compile(" +");
    private static String lower(String s){return s.toLowerCase(Locale.ROOT);}
    static boolean fables(String title){return FABLES.matcher(title).find();}
    static String subject(String context){int n=context.indexOf('\u0001');return n<0?context:context.substring(0,n);}
    static String aliases(String s,String context){
        if(!s.contains("Fables") || (!context.endsWith("\u0001Fables") && !fables(s)))return s;
        return FABLE_ALIAS.matcher(FABLES.matcher(s).replaceAll(WorkshopLexicon.get("terraria.fables"))).replaceAll(WorkshopLexicon.get("terraria.fables"));
    }
    static String normalize(String source,String result){
        if(BOSS.matcher(source).find())result=WRONG_BOSS.matcher(result).replaceAll("Boss");
        if(fables(source) || source.contains(WorkshopLexicon.get("terraria.fables")))result=FABLE_RESULT.matcher(result).replaceAll(WorkshopLexicon.get("terraria.fables"));
        if(source.contains("Wall of Flesh"))result=result.replace(WorkshopLexicon.get("terraria.wallOfFleshSource"),WorkshopLexicon.get("terraria.wallOfFlesh"));
        if(source.contains("Hardmode"))result=result.replace(WorkshopLexicon.get("terraria.hardcore"),WorkshopLexicon.get("terraria.hardmode")).replace(WorkshopLexicon.get("terraria.difficultMode"),WorkshopLexicon.get("terraria.hardmode"));
        return result.replace(WorkshopLexicon.get("terraria.repeatedMod"),WorkshopLexicon.get("terraria.mod"));
    }
    static boolean missingBoss(String raw,String result){return BOSS.matcher(raw).find() && !result.contains("Boss");}
    private static String stat(String key){
        WorkshopGlossary lex=WorkshopGlossary.current;
        String value=lex.lookup(key,"zh");
        if(value!=null)return value;
        Matcher m=CLASS.matcher(key);
        if(m.matches()){
            String base=lex.lookup(m.group(1)+" Damage","zh"), tail=lex.lookup(m.group(2),"zh");
            if(base!=null && base.endsWith(WorkshopLexicon.get("terraria.damage")) && tail!=null)return base.substring(0,base.length()-2)+tail;
        }
        return null;
    }
    private static String noun(String word){
        switch(lower(word)){
            case "weapon":case "weapons":return WorkshopLexicon.get("terraria.weapon");
            case "boss":case "bosses":return "Boss";
            case "biome":case "biomes":return WorkshopLexicon.get("terraria.biome");
            case "enemy":case "enemies":return WorkshopLexicon.get("terraria.enemy");
            case "item":case "items":return WorkshopLexicon.get("terraria.item");
            case "accessory":case "accessories":return WorkshopLexicon.get("terraria.accessory");
            case "armor set":case "armor sets":return WorkshopLexicon.get("terraria.armor");
            case "npc":case "npcs":return "NPC";
            case "pet":case "pets":return WorkshopLexicon.get("terraria.pet");
            case "mount":case "mounts":return WorkshopLexicon.get("terraria.mount");
            case "event":case "events":return WorkshopLexicon.get("terraria.event");
            case "recipe":case "recipes":return WorkshopLexicon.get("terraria.recipe");
            case "buff":case "buffs":return WorkshopLexicon.get("terraria.buff");
            case "debuff":case "debuffs":return WorkshopLexicon.get("terraria.debuff");
            case "projectile":case "projectiles":return WorkshopLexicon.get("terraria.projectile");
            case "treasure bag":return WorkshopLexicon.get("terraria.treasureBag");
            default:return null;
        }
    }
    private static String names(String key){
        WorkshopGlossary lex=WorkshopGlossary.current;
        String value=lex.lookup(key,"zh");
        if(value!=null)return value;
        String[] parts=DELIM.split(key);
        if(parts.length<2)return null;
        for(int i=0;i<parts.length;++i){
            parts[i]=lex.mod(parts[i]);if(parts[i]==null)return null;
        }
        return String.join("、",parts);
    }
    private static String entity(String key){
        String name=WorkshopGlossary.current.lookup(key,"zh");
        return name!=null?name:WorkshopGlossary.current.lookup("The "+key,"zh");
    }
    static String direct(String input,boolean title,String context){
        if(input.length()>240)return null;
        WorkshopGlossary lex=WorkshopGlossary.current;
        String s=SPACES.matcher(input).replaceAll(" ");
        if(!s.equals(input)){String name=lex.lookup(s,"zh");if(name!=null)return name;}
        if(s.equals("Fables") && context.endsWith("\u0001Fables"))return WorkshopLexicon.get("terraria.fables");
        if(s.indexOf(' ')==-1){
            String expanded=CAMEL.matcher(s).replaceAll(" ");
            if(!expanded.equals(s)){s=expanded;String name=lex.lookup(s,"zh");if(name!=null)return name;}
        }
        Matcher m=SUFFIX.matcher(s);
        if(m.matches()){
            String mod=lex.mod(m.group(1)),suffix=lex.lookup(m.group(2),"zh");
            if(mod!=null){
                switch(lower(m.group(2))){case "wiki":suffix=WorkshopLexicon.get("terraria.wiki");break;case "ost":suffix=WorkshopLexicon.get("terraria.soundtrack");break;case "mod":return mod;}
                if(suffix!=null)return mod+suffix;
            }
        }
        m=CLASS.matcher(s);if(m.matches())return stat(s);
        m=MODIFIER.matcher(s);
        if(m.matches()){
            String base=stat(m.group(1));if(base==null)return null;
            switch(lower(m.group(2))){case "multiplier":return base+WorkshopLexicon.get("terraria.multiplier");case "bonus":return base+WorkshopLexicon.get("terraria.bonus");case "modifier":return base+WorkshopLexicon.get("terraria.modifier");case "cap":return base+WorkshopLexicon.get("terraria.cap");default:return base+WorkshopLexicon.get("terraria.scaling");}
        }
        m=OPTION.matcher(s);
        if(m.matches()){
            String label=stat(m.group(2));if(label==null)return null;
            switch(lower(m.group(1))){case "enable":return WorkshopLexicon.get("terraria.enable")+label;case "disable":return WorkshopLexicon.get("terraria.disable")+label;case "show":return WorkshopLexicon.get("terraria.show")+label;case "hide":return WorkshopLexicon.get("terraria.hide")+label;default:return WorkshopLexicon.get("terraria.toggle")+label;}
        }
        if(title)return null;
        String end=s.endsWith(".")?"。":s.endsWith("!")?"！":"";
        m=STAT.matcher(s);
        if(m.matches()){
            String label=stat(m.group(3));if(label==null)return null;
            return label+(m.group(2)==null?" ":m.group(2).equalsIgnoreCase("increased ")?WorkshopLexicon.get("terraria.increase"):WorkshopLexicon.get("terraria.decrease"))+m.group(1)+end;
        }
        m=CHANGE.matcher(s);
        if(m.matches()){
            String label=stat(m.group(2));if(label==null)return null;
            String verb=lower(m.group(1));return label+(verb.startsWith("i")||verb.startsWith("b")?WorkshopLexicon.get("terraria.increase"):WorkshopLexicon.get("terraria.decrease"))+m.group(3)+end;
        }
        m=DEPENDENCY.matcher(s);
        if(m.matches()){
            String mod=names(m.group(2));if(mod==null)return null;
            String verb=lower(m.group(1));
            if(verb.startsWith("support"))return WorkshopLexicon.get("terraria.supports")+mod+end;
            if(verb.startsWith("incompatible")||verb.startsWith("not "))return WorkshopLexicon.get("terraria.with")+mod+WorkshopLexicon.get("terraria.incompatible")+end;
            if(verb.endsWith("with"))return WorkshopLexicon.get("terraria.with")+mod+WorkshopLexicon.get("terraria.compatible")+end;
            return WorkshopLexicon.get("terraria.requires")+mod+end;
        }
        m=COUNTS.matcher(s);
        if(m.matches()){
            String[] parts=DELIM.split(m.group(1));
            for(int i=0;i<parts.length;i++){
                Matcher item=ITEM.matcher(parts[i]);if(!item.matches())return null;
                String name=noun(item.group(3));if(name==null)return null;
                String unit=name.equals(WorkshopLexicon.get("terraria.armor"))?WorkshopLexicon.get("terraria.suitCount"):name.equals("Boss")||name.equals("NPC")?WorkshopLexicon.get("terraria.entityCount"):WorkshopLexicon.get("terraria.typeCount");
                parts[i]=item.group(1)+unit+(item.group(2)==null?"":WorkshopLexicon.get("terraria.new"))+name;
            }
            return WorkshopLexicon.get("terraria.thisModAdds")+String.join("、",parts)+end;
        }
        m=DROP.matcher(s);
        if(m.matches()){
            String name=entity(m.group(1)),mode=m.group(4)==null?"":lex.lookup(m.group(4),"zh");
            if(name!=null && mode!=null)return (mode.isEmpty()?"":WorkshopLexicon.get("terraria.in")+mode+WorkshopLexicon.get("terraria.during"))+name+WorkshopLexicon.get("terraria.drops")+(m.group(2)==null?"":WorkshopLexicon.get("terraria.new"))+noun(m.group(3))+end;
        }
        m=UNLOCK.matcher(s);
        if(m.matches()){
            String name=entity(m.group(1)),mode=lex.lookup(m.group(3),"zh");
            if(name!=null && mode!=null)return WorkshopLexicon.get("terraria.defeat")+name+WorkshopLexicon.get("terraria.after")+(m.group(2).equalsIgnoreCase("enter")?WorkshopLexicon.get("terraria.enter"):WorkshopLexicon.get("terraria.unlock"))+mode+end;
        }
        m=BERSERK.matcher(s);
        if(m.matches()){
            String name=entity(m.group(1)),area=entity(m.group(3));
            if(m.group(3).equalsIgnoreCase("jungle"))area=WorkshopLexicon.get("terraria.jungle");
            if(name!=null && area!=null)return name+WorkshopLexicon.get("terraria.in")+area+(m.group(2).equalsIgnoreCase("in")?WorkshopLexicon.get("terraria.inside"):WorkshopLexicon.get("terraria.outside"))+WorkshopLexicon.get("terraria.enraged")+end;
        }
        return null;
    }
}
