package app.com.tmlpocket.feature.launcher.ui;

import java.util.*;
import java.util.regex.*;

/** Find nicknames in the complete visible description, before bold/link runs split a credit. */
final class WorkshopCredits {
    private static final String GROUP = "(?:(?:our|my|the|special|all|gold|silver|bronze|patreon|ko-fi) +)*" +
        "(?:sponsors?|patrons?|supporters?|donors?|donators?|backers?|contributors?|credits|special thanks(?: to)?|thanks to|acknowledg(?:e)?ments|patreons?)" +
        WorkshopLexicon.get("credits.groupPattern") +
        "|спонсоры|благодарности|поддержали|patrocinadores|apoiadores|agradecimientos|agradecimentos|donantes|doadores|créditos";
    private static final String ROLE = "authors?|developers?|artists?|translators?|testers?|coders?|spriters?|programmers?|composers?|maintainers?|" +
        WorkshopLexicon.get("credits.rolePattern");
    private static final Pattern LABEL = Pattern.compile("(?iu)^(?:(?:(?:special )?thanks? to |thank you to )?("+GROUP+")|(?:"+ROLE+"))(?:(?: *[:：]| +[-–—]) *|[!！]?$)");
    private static final Pattern BY = Pattern.compile(WorkshopLexicon.get("credits.byPattern"));
    private static final Pattern HANDLE = Pattern.compile("(?<![\\p{L}\\p{N}_./+%-])@[\\p{L}\\p{N}_]+(?:[.-][\\p{L}\\p{N}_]+)*(?:#\\d{4})?|(?<![\\p{L}\\p{N}_])[\\p{L}\\p{N}_]+#\\d{4}\\b");
    private static final Pattern END = Pattern.compile(WorkshopLexicon.get("credits.endPattern"));
    private static final Pattern PROSE = Pattern.compile(WorkshopLexicon.get("credits.prosePattern"));
    private static final Pattern BULLET = Pattern.compile("^[\\s•·*★♥♡◆▶–—-]*");
    // A track is a credit followed by a title, not one sentence. Keep the separator
    // with the credit so even a model that rewrites punctuation never sees it.
    private static final Pattern TRACK = Pattern.compile("^(.{1,72}?)(?:[ \\t\\u00a0]+[-–—−][ \\t\\u00a0]+| *[–—] *)(?=\\S)");
    private static final Pattern MUSIC = Pattern.compile(WorkshopLexicon.get("credits.musicPattern"));
    private static final Pattern DOKURO = Pattern.compile("(?i)(?<![\\p{L}\\p{N}_@./-])DM[ \\t\\u00a0]*DOKURO(?![\\p{L}\\p{N}_/-])");
    private static final Pattern SEPARATOR = Pattern.compile("(?i)[,，、;；|&\\n]|\\s+and\\s+|[ \\t\\u00a0]*[–—−][ \\t\\u00a0]*|[ \\t\\u00a0]+-[ \\t\\u00a0]+");
    private static final Pattern WORD_NAME = Pattern.compile("[\\p{L}]+(?: +[\\p{L}]+){0,4}");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z])(?=[A-Z][a-z])");
    // Ordinary nickname senses take precedence over NPC names (Cloud, for example).
    private static final Map<String,String> WORDS = new HashMap<>();
    static {
        for(String pair:(WorkshopLexicon.get("credits.nicknameWords")).split(" ")) {
            int split=0;
            while(pair.charAt(split)<128)split++;
            WORDS.put(pair.substring(0,split),pair.substring(split));
        }
    }
    private static String nickname(String raw) {
        if(DOKURO.matcher(raw).matches())return WorkshopLexicon.get("credits.dmDokuro");
        if(raw.equalsIgnoreCase("Dokuro"))return WorkshopLexicon.get("credits.dokuro");
        if(raw.equalsIgnoreCase("Heart Plus Up"))return WorkshopLexicon.get("credits.heartPlusUp");
        if(raw.length()>72 || !WORD_NAME.matcher(raw).matches())return raw;
        String name=CAMEL.matcher(raw).replaceAll(" ").replaceAll(" +"," ");
        String key=name.toLowerCase(Locale.ROOT);
        if(key.equals("cloud"))return WorkshopLexicon.get("credits.cloud");
        String exact=WorkshopGlossary.current.lookup(name,"zh");
        if(exact!=null)return exact;
        // Require every part to be a known word. Never translate just the 'Music' in CDMusic.
        StringBuilder out=new StringBuilder();
        for(String word:key.split(" ")) {
            String value=WORDS.get(word);
            if(value==null)return raw;
            out.append(value);
        }
        return out.toString();
    }
    static String localize(String text) {
        if(text.isEmpty() || text.length()>4096)return text;
        StringBuilder out=new StringBuilder();
        Matcher separator=SEPARATOR.matcher(text);
        int at=0;
        do {
            boolean more=separator.find();
            int end=more?separator.start():text.length(), left=at, right=end;
            while(left<right && Character.isWhitespace(text.charAt(left)))left++;
            while(right>left && (Character.isWhitespace(text.charAt(right-1)) || text.charAt(right-1)=='!'))right--;
            out.append(text,at,left).append(nickname(text.substring(left,right))).append(text,right,end);
            if(!more)break;
            out.append(separator.group());at=separator.end();
        }while(at<text.length());
        return out.toString();
    }
    private static boolean names(String text) {
        if(text.isEmpty() || PROSE.matcher(text).find())return false;
        for(String part:text.split("[,，、;；|&]"))if(part.trim().split("\\s+").length>5)return false;
        return true;
    }
    static Map<Integer,Integer> ranges(String text) {
        Map<Integer,Integer> ranges=new TreeMap<>();
        Matcher handles=HANDLE.matcher(text);
        while(handles.find())ranges.put(handles.start(),handles.end());
        Matcher artist=DOKURO.matcher(text);
        while(artist.find())ranges.put(artist.start(),artist.end());
        boolean roster=false, awaitingNames=false, music=false;
        boolean soundtrack=DOKURO.matcher(text).find();
        int offset=0;
        for(String line:text.split("\n",-1)) {
            int base=offset; offset+=line.length()+1;
            Matcher prefix=BULLET.matcher(line); prefix.find();
            String body=line.substring(prefix.end()).trim(); base+=prefix.end();
            if(body.isEmpty()){if(!awaitingNames){roster=false;music=false;}continue;}
            awaitingNames=false;
            if(MUSIC.matcher(body).matches()) { music=true; roster=false; awaitingNames=true; continue; }
            Matcher label=LABEL.matcher(body), by=BY.matcher(body);
            Matcher track=TRACK.matcher(body);
            if(track.find() && !label.lookingAt() && !by.find() &&
                    (music || soundtrack || (!roster && !nickname(track.group(1)).equals(track.group(1)))) &&
                    names(track.group(1).replaceFirst("!$", ""))) {
                ranges.merge(base,base+track.end(),Math::max);
                continue;
            }
            music=false;
            label.reset(); by.reset();
            int start;
            if(label.find()) {
                roster=label.end()==body.length() && (label.group(1)!=null || body.endsWith(":") || body.endsWith("："));
                awaitingNames=roster;
                start=label.end();
            } else if(by.find()) {
                start=by.end(); roster=false;
            } else if(roster) start=0;
            else continue;
            if(start>=body.length())continue;
            Matcher end=END.matcher(body).region(start,body.length());
            int stop=end.find()?end.start():body.length();
            String name=body.substring(start,stop).trim();
            if(!names(name)){roster=false;continue;}
            ranges.merge(base+start,base+stop,Math::max);
        }
        return ranges;
    }
}
