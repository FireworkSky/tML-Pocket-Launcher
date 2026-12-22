package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Data is optional on legacy installations. Publish a complete immutable index only after verification. */
final class WorkshopGlossary {
    static final String FILE="workshop-v2.dat";
    static final int SIZE=735874;
    private static final String HASH="89b008d70b5922c716f3a79f8758ec18490cac7fb55498587fb3fcedcf763a20";
    private final Map<String,String> modNames=new HashMap<>(), gameTerms=new HashMap<>();
    private static final Pattern SEPARATORS=Pattern.compile("[ :：’'\\-–—]+" );
    private static String compact(String text){return SEPARATORS.matcher(key(text)).replaceAll("");}
    String mod(String text){return modNames.get(compact(text));}
    private void extra(byte[] bytes,boolean mod){
        for(String line:new String(bytes, StandardCharsets.UTF_8).split("\n")){
            String[] fields=line.split("\t");
            if(mod)modNames.put(compact(fields[0]),fields[1]);
            else gameTerms.put(key(fields[0]),fields[1]);
        }
    }
    private static final List<String> LANG=Arrays.asList("en","zh","ru","es","pt");
    private static final Pattern WORD=Pattern.compile("[\\p{L}0-9'’+\\-]+(?: +[\\p{L}0-9'’+\\-]+){0,5}");
    private static final Pattern TOKEN=Pattern.compile("[\\p{L}0-9'’+\\-]+");
    private static final Pattern SLIME_LIST=Pattern.compile("(?i)\\b(lava|rainbow|mother|dungeon|ice)(?= *, *(?:lava|rainbow|mother|dungeon|ice|basic|balloon|spiked|green|blue|red)\\b)");
    private final Map<String,String[]> exact=new HashMap<>(), mods=new HashMap<>(), common=new HashMap<>();
    final Map<String,int[]> profile=new HashMap<>();
    static volatile WorkshopGlossary current=new WorkshopGlossary();
    static byte[] verified(InputStream input) throws Exception {
        byte[] data=new byte[SIZE];
        new DataInputStream(input).readFully(data);
        if (input.read()!=-1) throw new IOException("size");
        StringBuilder hex=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(data)) hex.append(Integer.toHexString(256+(b&255)).substring(1));
        if(!HASH.contentEquals(hex)) throw new IOException("digest");
        return data;
    }
    private WorkshopTermPack overrides;
    static WorkshopGlossary load(File dir) throws Exception {
        WorkshopGlossary lex=new WorkshopGlossary();
        File f=new File(dir,FILE);
        if(!f.exists()) return lex;
        byte[] bytes;
        try(InputStream in=new FileInputStream(f)){ bytes=verified(in); }
        DataInputStream data=new DataInputStream(new ByteArrayInputStream(bytes));
        DataInputStream p=new DataInputStream(new ByteArrayInputStream(section(data)));
        for(int i=p.readInt();i>0;i--) lex.profile.put(p.readUTF(),new int[]{p.readUnsignedByte(),p.readUnsignedByte(),p.readUnsignedByte()});
        lex.index(section(data),lex.common);
        lex.index(section(data),lex.mods);
        lex.index(section(data),lex.exact);
        for(String[] row:lex.mods.values())lex.modNames.put(compact(row[0]),row[1]);
        lex.extra(section(data),true);
        lex.extra(section(data),false);
        if(data.available()!=0)throw new IOException("size");
        lex.overrides=WorkshopTermPack.load(dir);
        return lex;
    }
    private static byte[] section(DataInputStream in) throws IOException {
        int len=in.readInt(); if(len<0||len>in.available())throw new IOException("size");
        byte[] buf=new byte[len];in.readFully(buf);return buf;
    }
    private void index(byte[] bytes,Map<String,String[]> index){
        for(String line:new String(bytes, StandardCharsets.UTF_8).split("\n")){
            String[] row=line.split("\t");
            for(String value:row){
                String key=key(value);
                String[] old=index.get(key);
                if(old==null)index.put(key,row);
                else if(index==exact && !Arrays.equals(old,row))index.put(key,new String[0]); // ambiguous
            }
        }
    }
    private static String key(String s){return s.replace('’','\'').toLowerCase(Locale.ROOT);}
    private static String at(String[] row,int dest){return row==null||row.length==0||dest<0?null:row[dest<row.length?dest:0];}
    String lookup(String source,String lang){
        if(source.length()>110)return null;
        int dest=LANG.indexOf(lang);String k=key(source);
        if(dest==1){
            String local=gameTerms.get(k);
            if(local==null)local=mod(k);
            if(local!=null)return local;
        }
        String value=at(common.get(k),dest);
        if(value==null)value=at(mods.get(k),dest);
        if(value==null)value=at(exact.get(k),dest);
        return value;
    }
    String correct(String lang,String source,String translation){
        return overrides==null ? translation : overrides.correct(lang,source,translation);
    }
    String expandedLabel(String s,String lang){
        return overrides==null ? null : overrides.lookup(s,lang);
    }
    String label(String s,String lang){
        String phrase=expandedLabel(s,lang);
        if(phrase!=null)return phrase;
        String val=lookup(s,lang);
        if(val!=null)return val;
        if(s.endsWith(":")||s.endsWith("：")){
            val=lookup(s.substring(0,s.length()-1).trim(),lang);
            if(val!=null)return val+(lang.equals("zh")?"：":":");
        }
        return null;
    }
    // Match longest phrases on word boundaries. Do not substitute ordinary single words in prose.
    String localize(String text,String lang){
        int dest=LANG.indexOf(lang);
        if(dest<0||exact.isEmpty())return text;
        String lower=key(text);
        if(lower.contains("slime") && (lower.contains("rainbow,")||lower.contains("mother,"))) {
            text=SLIME_LIST.matcher(text).replaceAll("$1 Slime");
        }
        StringBuilder out=new StringBuilder(); int cursor=0;
        Matcher tokens=TOKEN.matcher(text), phrases=WORD.matcher(text);
        while(tokens.find(cursor)){
            int start=tokens.start();
            phrases.region(start,text.length());if(!phrases.lookingAt())break;
            int end=phrases.end(); String translated=null;
            while(end>start){
                String original=text.substring(start,end), k=key(original);
                boolean multi=end>tokens.end();
                if(dest==1 && (multi || Character.isUpperCase(text.charAt(start)))) translated=mod(original);
                if(dest==1 && translated==null && (multi || k.indexOf('-')>=0 || k.equals("boss") || k.equals("prehardmode") || k.equals("minions") || k.equals("plantera") || k.equals("skeletron")))translated=gameTerms.get(k);
                if(translated==null && (multi || Character.isUpperCase(text.charAt(start)))) translated=at(mods.get(k),dest);
                if(translated==null && (multi||k.equals("hardmode")||k.equals("vanilla")))translated=at(common.get(k),dest);
                if(translated==null && multi)translated=at(exact.get(k),dest);
                if(translated==null && multi && k.endsWith("slimes"))translated=at(exact.get(k.substring(0,k.length()-1)),dest);
                if(translated!=null)break;
                end=text.lastIndexOf(' ',end-1);
            }
            if(translated==null){out.append(text,cursor,tokens.end());cursor=tokens.end();}
            else {out.append(text,cursor,start).append(translated);cursor=end;}
        }
        return out.append(text,cursor,text.length()).toString();
    }
}
