package app.com.tmlpocket.feature.launcher.ui;

import java.util.*;
import java.util.regex.*;

/** Preserve protected content, formatting and numbers around translated text. */
final class WorkshopWords {
    interface Translator { String apply(String input) throws Exception; }
    private static final Pattern LETTER = Pattern.compile("\\p{L}");
    private static final Pattern KEEP = Pattern.compile(
        "(?i)(?:https?://|steam://|www\\.)\\S+|[\\w.+-]+@[\\w.-]+\\.\\w+|`[^`\\n]*`|\\{[^{}\\n]*\\}|\\[[^\\]\\n]*\\]|"+
        "(?:[a-z]:)?(?:[\\w.-]+[/\\\\])+[\\w.-]+|\\b[\\w.-]+\\.(?:json|zip|tmod|cs|dll|txt|png|ini|toml|cfg|wld|plr)\\b|"+
        "\\b\\w+_\\w+\\b|\\bv\\d+(?:\\.\\d+)+\\b|\\b\\d+(?:\\.\\d+){2,}\\b|\\r?\\n(?:[ \\t]*\\r?\\n)*|[★▶◆]+");
    private static final Pattern BULLET=Pattern.compile("^([ \\t]*(?:[•·*\\-] +)?)");
    private static final Pattern NUMBER=Pattern.compile("[+＋−-]?\\d+(?:[.,]\\d+)*(?:[ \\u00a0]*[%％])?");
    private static final Pattern LEAK=Pattern.compile(WorkshopLexicon.get("words.leakPattern"));
    private static final Pattern BAD=Pattern.compile(WorkshopLexicon.get("words.badOutputPattern"));
    private static final Pattern SLOT=Pattern.compile("QZ([A-Z])ZQ",Pattern.CASE_INSENSITIVE);
    private static final Pattern HAN=Pattern.compile("\\p{IsHan}"), CYR=Pattern.compile("\\p{IsCyrillic}"), LATIN=Pattern.compile("\\p{IsLatin}");
    private static boolean needs(String s,String target) {
        return LETTER.matcher(s).find() && WorkshopLanguage.needs(s,target);
    }

    static List<String> chunks(String text) {
        List<String> result=new ArrayList<>();
        int at=0;
        Matcher m=KEEP.matcher(text);
        while(m.find()) {
            split(text.substring(at,m.start()),result);
            result.add(m.group());
            at=m.end();
        }
        split(text.substring(at),result);
        return result;
    }
    private static void split(String part, List<String> out) {
        int start=0;
        while (start<part.length()) {
            int end=Math.min(start+420,part.length());
            if (end<part.length()) {
                int sep=part.lastIndexOf('\n',end-1);
                if (sep<start+200) sep=part.lastIndexOf(". ",end-1);
                if (sep<start+200) sep=part.lastIndexOf(' ',end-1);
                if (sep>=start+200) end=sep+1;
                if (Character.isHighSurrogate(part.charAt(end-1))) end--;
            }
            out.add(part.substring(start,end)); start=end;
        }
    }
    static boolean translatable(String s,String target){
        if (KEEP.matcher(s).matches()) return false;
        for (String line : s.split("\n")) if (needs(line,target)) return true;
        return false;
    }
    private static List<String> numbers(String s){
        ArrayList<String> result=new ArrayList<>();
        Matcher m=NUMBER.matcher(s);while(m.find())result.add(m.group());return result;
    }
    static String translate(String chunk,String target,Translator model)throws Exception {
        return translate(chunk, target, false, "", model);
    }
    static String translate(String chunk,String target,boolean title,String context,Translator model)throws Exception {
        String[] lines=chunk.split("\n",-1);
        Map<String,String> seen=new HashMap<>();
        for(int i=0;i<lines.length;i++) {
            String raw=BULLET.matcher(lines[i]).replaceFirst("").trim();
            if(raw.isEmpty() || KEEP.matcher(raw).matches()) continue;
            String candidate=seen.get(raw);
            if(candidate==null){
                candidate=WorkshopTerms.quick(raw,target,title,context);
                if(candidate==null && needs(raw,target))candidate=one(raw,target,title,context,model);
                if(candidate==null)continue;
                seen.put(raw,candidate);
            }
            int offset=lines[i].indexOf(raw);
            lines[i]=lines[i].substring(0,offset)+candidate+lines[i].substring(offset+raw.length());
        }
        return String.join("\n",lines);
    }
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?。！？;；])\\s+");
    private static final Pattern COMMA = Pattern.compile("[,，]\\s+");
    // Reserve cuts for numeric literals first. Extra punctuation stays inside the
    // phrases rather than disabling fallback for the entire paragraph.
    private static List<String> recoveryParts(String raw) {
        TreeMap<Integer,Integer> cuts=new TreeMap<>();
        for(Pattern pattern:new Pattern[]{NUMBER,SENTENCE,COMMA}) {
            Matcher m=pattern.matcher(raw);
            while(cuts.size()<3 && m.find())cuts.put(m.start(),m.end());
        }
        List<String> parts=new ArrayList<>();
        int start=0;
        for(Map.Entry<Integer,Integer> cut:cuts.entrySet()) {
            parts.add(raw.substring(start,cut.getKey()));
            parts.add(raw.substring(cut.getKey(),cut.getValue()));
            start=cut.getValue();
        }
        parts.add(raw.substring(start));
        return parts;
    }
    private static String one(String raw,String lang,boolean title,String context,Translator model)throws Exception {
        String translated=attempt(raw,lang,title,context,model);
        if(title || !translated.equals(raw))return translated;
        // If both full-line attempts fail, salvage independent clauses, copying numbers
        // directly. No recursive fallback, and at most four extra model calls per line.
        List<String> parts=recoveryParts(raw);
        if(parts.size()==1)return raw;
        for(int j=0;j<parts.size();j+=2){
            String part=parts.get(j), phrase=part.trim();
            if(phrase.isEmpty() || !translatable(phrase,lang))continue;
            String candidate=WorkshopTerms.quick(phrase,lang,false,context);
            if(candidate==null)candidate=lang.equals("zh")?WorkshopTerms.translate(phrase,false,context,model):model.apply(phrase);
            String valid=checked(phrase,candidate,lang,false);
            if(valid!=null)parts.set(j,part.replace(phrase,valid));
        }
        String verified=checked(raw,String.join("",parts),lang,false);
        return verified==null?raw:verified;
    }
    private static String attempt(String raw,String lang,boolean title,String context,Translator model)throws Exception {
        String output=lang.equals("zh") ? WorkshopTerms.translate(raw,title,context,model)
            : model.apply(WorkshopGlossary.current.localize(raw,lang));
        if(raw.contains(WorkshopLexicon.get("words.mod")) || raw.toLowerCase(Locale.ROOT).matches(".*\\bmods?\\b.*")){
            switch(lang){
                case "es": case "pt": output=output.replaceAll("\\bmódulo(s?)\\b","mod$1");break;
                case "en": output=output.replaceAll("\\bmodule(s?)\\b","mod$1");break;
                case "ru": output=output.replaceAll("\\bмодуль\\b","мод").replaceAll("\\bмодуля\\b","мода").replaceAll("\\bмодулю\\b","моду").replaceAll("\\bмодуле\\b","моде");break;
            }
        }
        String ok=checked(raw,output,lang,title);
        if(ok!=null)return ok;
        // One bounded retry for this line only. Protect number identities even if the word order changes.
        List<String> values=numbers(raw);
        if(values.size()>26 || SLOT.matcher(raw).find())return raw;
        Matcher m=NUMBER.matcher(raw);StringBuffer masked=new StringBuffer();int i=0;
        while(m.find())m.appendReplacement(masked,"QZ"+(char)('A'+i++)+"ZQ");m.appendTail(masked);
        String retry=masked.toString();
        if(values.isEmpty()){
            if(!lang.equals("zh") && raw.length()<4)return raw;
            retry=raw.replaceAll("(?<=[a-z])(?=[A-Z])"," ").replaceFirst("[.。]$","");
            if(!raw.endsWith(".") && !raw.endsWith("。"))retry+=".";
        }
        String answer=model.apply(retry).trim();
        if(!values.isEmpty()){
            m=SLOT.matcher(answer);StringBuffer restored=new StringBuffer();boolean[] used=new boolean[values.size()];
            while(m.find()){
                int idx=Character.toUpperCase(m.group(1).charAt(0))-'A';
                if(idx>=values.size() || used[idx])return raw;
                used[idx]=true;m.appendReplacement(restored,Matcher.quoteReplacement(values.get(idx)));
            }
            for(boolean present:used)if(!present)return raw;
            answer=m.appendTail(restored).toString();
        } else if(!raw.endsWith(".") && !raw.endsWith("。")) answer=answer.replaceFirst("[.。]$","");
        ok=checked(raw,answer,lang,title);
        return ok==null?raw:ok;
    }
    private static String normalize(String s){return s.replace(" ","").replace("\u00a0","").replace('％','%').replace('−','-').replace('＋','+');}
    // The model often spells out plain counts. Only recover
    // unambiguous classifier-bound counts, never signs, percentages or decimals.
    private static final Pattern ZH_COUNT=Pattern.compile(
        WorkshopLexicon.get("words.countPrefix")+
        WorkshopLexicon.get("words.countSuffix"));
    private static String restoreCounts(String text,List<String> missing){
        Matcher m=ZH_COUNT.matcher(text);
        StringBuffer result=new StringBuffer();
        while(m.find()) {
            String value=m.group().equals(WorkshopLexicon.get("words.two"))?"2":String.valueOf(WorkshopLexicon.get("words.digits").indexOf(m.group()));
            if(!missing.remove(value))return null;
            m.appendReplacement(result,value);
        }
        return missing.isEmpty()?m.appendTail(result).toString():null;
    }
    static String checked(String raw,String answer,String lang,boolean title){
        String text=LEAK.matcher(answer.trim()).replaceFirst("").trim();
        if(lang.equals("zh")){
            text=WorkshopTerraria.normalize(raw,WorkshopTerms.normalizeNames(raw,text));
            if(WorkshopTerraria.missingBoss(raw,text) || text.contains(WorkshopLexicon.get("words.keepNumbersPrompt")) || text.contains(WorkshopLexicon.get("words.terrariaPrompt")))return null;
        }
        if(text.isEmpty() || text.equalsIgnoreCase(raw) || BAD.matcher(text).find() || text.length()>raw.length()*5+36 ||
                (title && (text.indexOf('\n')>=0 || text.length()>raw.length()*4+16)))return null;
        if(!(lang.equals("zh")?HAN:lang.equals("ru")?CYR:LATIN).matcher(text).find())return null;
        if(!lang.equals("zh") && !lang.equals("ru") && text.length()>20 && !lang.equals(WorkshopLanguage.detect(text)) && WorkshopLanguage.detect(text).equals(WorkshopLanguage.detect(raw)))return null;
        List<String> nums=numbers(raw);
        if(nums.isEmpty())return NUMBER.matcher(text).find()?null:text;
        Matcher m=NUMBER.matcher(text); StringBuffer fixed=new StringBuffer();
        while(m.find()){
            String n=normalize(m.group());int idx=-1;
            for(int j=0;j<nums.size();j++)if(normalize(nums.get(j)).equals(n)){idx=j;break;}
            if(idx<0)for(int j=0;j<nums.size();j++)if(normalize(nums.get(j)).equals("+"+n)){idx=j;break;}
            if(idx<0)return null;
            m.appendReplacement(fixed,Matcher.quoteReplacement(nums.remove(idx)));
        }
        String result=m.appendTail(fixed).toString();
        if(nums.isEmpty())return result;
        return lang.equals("zh")?restoreCounts(result,nums):null;
    }
}
