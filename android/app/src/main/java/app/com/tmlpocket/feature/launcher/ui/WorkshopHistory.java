package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Worker-only two-generation journal. Private to the active model slot. Cache errors are nonfatal. */
final class WorkshopHistory {
    private static final int LIMIT=1024*1024;
    private final Map<String,String> entries=new LinkedHashMap<String,String>(512,.75f,true){
        protected boolean removeEldestEntry(Map.Entry<String,String> e){return size()>4096;}
    };
    private final File recent,previous;
    WorkshopHistory(File dir){
        recent=new File(dir,"segments-v2");previous=new File(dir,"segments-v2.old");
        read(previous);read(recent);
    }
    private void read(File file){
        if(!file.isFile() || file.length()>LIMIT)return;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            while(in.available()>0){String key=in.readUTF(), value=in.readUTF();if(key.length()==64&&!value.isEmpty())entries.put(key,value);}
        }catch(IOException ignored){file.delete();}
    }
    static String key(String lang,boolean title,String context,String source) throws Exception {
        String raw=lang+"\0"+title+"\0"+context.length()+":"+context+source;
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex=new StringBuilder();for(byte b:digest)hex.append(Integer.toHexString(256+(b&255)).substring(1));return hex.toString();
    }
    String get(String key){return entries.get(key);}
    void put(String key,String value){
        if(value.length()>4096 || value.isEmpty())return;
        entries.put(key,value);
        try {
            if(recent.length()+68+3L*value.length()>LIMIT && !recent.renameTo(previous))return;
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(recent,true)))){
                out.writeUTF(key);out.writeUTF(value);
            }
        }catch(IOException ignored){} // No disk space must not disable translation.
    }
}
