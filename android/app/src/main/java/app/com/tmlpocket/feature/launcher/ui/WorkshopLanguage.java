package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Language hints only decide when to skip inference. The model sees the original text. */
final class WorkshopLanguage {
    private static final Pattern WORD=Pattern.compile("[a-zà-öø-ÿ]{2,}");
    private static final String[] LATIN={"en","es","pt"};
    private static void feature(int[] scores,String key,int weight){
        int[] f=WorkshopGlossary.current.profile.get(key);
        if(f!=null)for(int i=0;i<3;i++)scores[i]+=weight*f[i];
    }
    static String detect(String s){
        int han=0,cyr=0,latin=0,other=0;
        for(int i=0;i<s.length();){
            int c=s.codePointAt(i);i+=Character.charCount(c);
            if(!Character.isLetter(c))continue;
            switch(Character.UnicodeScript.of(c)){
                case HAN:han++;break;
                case CYRILLIC:cyr++;break;
                case LATIN:latin++;break;
                default:other++;
            }
        }
        if(other>0 && other*3>=latin)return "other";
        if(han>0 && han*4>=latin && han*2>=cyr)return "zh";
        if(cyr>0 && cyr*2>=latin)return "ru";
        if(latin<2)return "";
        int[] score={0,0,0};
        Matcher words=WORD.matcher(s.toLowerCase(Locale.ROOT));
        while(words.find()){
            String word=words.group();
            if(word.matches("mod|mods|npc|npcs|terraria|steam|boss|calamity|tmodloader"))continue;
            if(word.matches(".*[ñ].*|añade|agrega|armaduras|habilitar|desactivar|ajustes|juego|nuev[oa]s?|configuración|daño|mundo[s]?|enemigos|objetos|jugador|paquete"))score[1]+=450;
            if(word.matches(".*[ãõç].*|adiciona|adicionar|armaduras|ativar|desativar|jogo|nov[oa]s?|dano|inimigos|itens|jogador|pacote|configurações"))score[2]+=450;
            if(word.matches("adds|weapons?|armor|items?|enemies|settings|new|damage|blocks?|enable|disable|requires?|health|storage|magic|checklist|browser|recipes?|worlds?|texture|resource|pack|music|config|general|hardmode|player|spawn|rate|speed|multiplier|toggle|vanilla"))score[0]+=450;
            feature(score,"="+word,4);
            String padded=" "+word+" ";
            for(int i=0;i+3<=padded.length();i++)feature(score,padded.substring(i,i+3),1);
        }
        int best=0;
        for(int i=1;i<3;i++)if(score[i]>score[best])best=i;
        return LATIN[best];
    }
    static boolean needs(String s,String target){
        String direct=WorkshopGlossary.current.label(s,target);
        if(direct!=null)return !direct.equalsIgnoreCase(s);
        String lang=detect(s);
        if(target.equals("zh") && lang.equals("zh"))return !WorkshopGlossary.current.localize(s,target).equals(s);
        return !lang.isEmpty() && !lang.equals(target);
    }
}
