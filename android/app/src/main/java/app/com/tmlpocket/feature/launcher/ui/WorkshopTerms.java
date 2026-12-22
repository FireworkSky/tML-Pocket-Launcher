package app.com.tmlpocket.feature.launcher.ui;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Chinese workshop terminology. Never infer the meaning of a bare 'bar' from the game alone. */
final class WorkshopTerms {
    private static final Pattern NOISE = Pattern.compile("(?i)https?://\\S+|\\[[^\\]]*\\]|<[^>]*>|\\s+");
    private static final Pattern HEALTH = Pattern.compile(WorkshopLexicon.get("terms.healthPattern"));
    private static final Pattern MANA = Pattern.compile(WorkshopLexicon.get("terms.manaPattern"));
    private static final Pattern METAL = Pattern.compile("(?i)\\b(?:gold|iron|copper|silver|tin|lead|platinum|metal|ore|tungsten|hellstone|hallowed) bars?\\b");
    private static final Pattern BAR = Pattern.compile("(?i)\\bbars?\\b");
    private static final Pattern OTHER = Pattern.compile("(?i)\\b(?:tavern|pub|drinks?|beer|cocktails?|ingots?|smelt|ores?|hotbar|progress bar|status bar|bar charts?)\\b");
    private static final Pattern BAR_NAME = Pattern.compile("(?i)(?:(fancy|beautiful|pretty|better|improved|simple|minimalist|custom|animated|enhanced) +)?(?:(enemy|boss|player|npc) +)?(?:(health|life|hp|mana|mp)[ -]*)?bars?");
    private static final Pattern OWNER = Pattern.compile("^([\\p{L}\\d_.-]+['’]s +)(.+)$");
    private static final Pattern BRAND = Pattern.compile("(?:tModLoader|tML|Fargo|Discord|Steam|GitHub|YouTube|[A-Z]{2,8})");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z])(?=[A-Z][a-z])");
    private static final Pattern SUFFIX = Pattern.compile("(?i)(.+?) +(?:[-:–—] +)?(texture pack|resource pack|music pack|music|soundtrack|translation|add-on)");
    private static final Pattern DROP = Pattern.compile("(?i)(?:basically[, ]+)?every (\\d+) kills (?:on|of) (?:a specific|the same) (?:mob|enemy) gives you an extra \\+?(\\d+(?:\\.\\d+)?)% drop chance for any item it drops that has a base rate of (\\d+(?:\\.\\d+)?)% or lower[.!]?");
    private static final Pattern TWO = Pattern.compile("(?i)two (?:types|styles|kinds) of bars(:?)");
    private static final Pattern BAD_TITLE = Pattern.compile(WorkshopLexicon.get("terms.badTitlePattern"));
    private static final Pattern WRONG_BAR = Pattern.compile(WorkshopLexicon.get("terms.wrongBarPattern"));

    static String summary(String description) {
        String raw = description.substring(0, Math.min(480, description.length()));
        String clean = NOISE.matcher(raw).replaceAll(" ").trim().replaceAll(" +", " ");
        int end = Math.min(clean.length(), 96);
        if (end > 0 && Character.isHighSurrogate(clean.charAt(end-1))) end--;
        return clean.substring(0, end);
    }

    static String topic(String text) {
        boolean health = HEALTH.matcher(text).find(), mana = MANA.matcher(text).find();
        if (health == mana || METAL.matcher(text).find() || OTHER.matcher(text).find()) return "";
        return health ? WorkshopLexicon.get("terms.healthBar") : WorkshopLexicon.get("terms.manaBar");
    }

    static String bar(String source, String subject) {
        String local = topic(source);
        if (!local.isEmpty()) return local;
        if (!BAR.matcher(source).find() || HEALTH.matcher(source).find() || MANA.matcher(source).find()
                || METAL.matcher(source).find() || OTHER.matcher(source).find()) return "";
        return WorkshopTerraria.subject(subject);
    }

    static String quick(String source, String target, boolean title, String context) {
        WorkshopGlossary lex=WorkshopGlossary.current;
        String value=lex.label(source,target);
        if(value!=null)return value;
        if(BRAND.matcher(source).matches())return source;
        if(target.equals("zh")){
            value=WorkshopTerraria.direct(source,title,context);
            if(value!=null)return value;
        }
        if(title){
            Matcher m=SUFFIX.matcher(source);
            if(m.matches()){
                String name=lex.lookup(m.group(1),target), suffix=lex.lookup(m.group(2),target);
                if(name==null && BRAND.matcher(m.group(1)).matches())name=m.group(1);
                if(name!=null && suffix!=null)return name+(target.equals("zh")?"":" · ")+suffix;
            }
            String spaced=CAMEL.matcher(source).replaceAll(" ");
            if(!spaced.equals(source)){
                value=lex.lookup(spaced,target); if(value!=null)return value;
            }
        }
        if(!target.equals("zh"))return null;
        Matcher drop=DROP.matcher(source);
        if(drop.matches())return WorkshopLexicon.get("terms.killEvery")+drop.group(1)+WorkshopLexicon.get("terms.dropLimit")+drop.group(3)+WorkshopLexicon.get("terms.dropRate")+drop.group(2)+WorkshopLexicon.get("terms.percentagePoints");
        return direct(source,title,bar(source,title?topic(context):context));
    }

    static String direct(String source, boolean title, String subject) {
        Matcher two = TWO.matcher(source);
        if (!subject.isEmpty() && two.matches()) return WorkshopLexicon.get("terms.two") + subject + WorkshopLexicon.get("terms.styles") + (two.group(1).isEmpty() ? "" : "：");
        if (!title) return null;
        Matcher m = BAR_NAME.matcher(source);
        if (m.matches() && !subject.isEmpty()) {
            String who = m.group(2);
            String noun = (who == null ? "" : who.equalsIgnoreCase("enemy") ? WorkshopLexicon.get("terms.enemy") :
                    who.equalsIgnoreCase("player") ? WorkshopLexicon.get("terms.player") : who.toUpperCase(Locale.ROOT)) + subject;
            String style = m.group(1);
            if (style == null) return noun;
            switch (style.toLowerCase(Locale.ROOT)) {
                case "fancy": case "pretty": case "beautiful": return noun + WorkshopLexicon.get("terms.fancy");
                case "simple": case "minimalist": return WorkshopLexicon.get("terms.simple") + noun;
                case "animated": return WorkshopLexicon.get("terms.animated") + noun;
                case "custom": return WorkshopLexicon.get("terms.custom") + noun;
                default: return noun + WorkshopLexicon.get("terms.improved");
            }
        }
        return null;
    }

    // An English game name may acquire an edition number in Chinese. Only normalize
    // the recognized title, not free-standing numbers (damage, drop rates, etc.).
    private static final Pattern SKYRIM = Pattern.compile("(?i)\\bSkyrim\\b");
    private static final Pattern SKYRIM_ZH = Pattern.compile(WorkshopLexicon.get("terms.skyrimPattern"));
    static String normalizeNames(String source, String translation) {
        String lower = source.toLowerCase(Locale.ROOT);
        if (lower.contains("right to left") && !lower.contains("left to right")) {
            translation = translation.replace(WorkshopLexicon.get("terms.leftToRight"), WorkshopLexicon.get("terms.rightToLeft")).replace(WorkshopLexicon.get("terms.fromLeft"), WorkshopLexicon.get("terms.fromRight")).replace(WorkshopLexicon.get("terms.leftwardsSource"), WorkshopLexicon.get("terms.rightwardsTarget"));
        }
        if (SKYRIM.matcher(source).find() && !source.matches(WorkshopLexicon.get("terms.skyrimVersionPattern")))
            return SKYRIM_ZH.matcher(translation).replaceAll(WorkshopLexicon.get("terms.skyrimTitle"));
        return translation;
    }

    static String translate(String input, boolean title, String context, WorkshopWords.Translator model) throws Exception {
        String owner = "";
        if (title) {
            Matcher m = OWNER.matcher(input);
            if (m.matches()) { owner = m.group(1); input = m.group(2); }
        }
        String subject = bar(input, title ? topic(context) : context);
        String direct = quick(input,"zh",title,context);
        if (direct != null) return owner + direct;
        String prepared = WorkshopGlossary.current.localize(input,"zh");
        if(!title)prepared=WorkshopTerraria.aliases(prepared,context);
        if (title && !prepared.equals(input) && !prepared.matches(".*[A-Za-z]{2,}.*"))return owner+prepared;
        if (title && prepared.equals(input)) prepared=CAMEL.matcher(input).replaceAll(" ");
        if (!title && !prepared.equals(input) && WorkshopLanguage.detect(input).equals("zh"))return prepared;
        // A translated enumeration is already complete. Do not have the model regenerate each name.
        Matcher list=Pattern.compile("(?i)^(?:this mod|the mod|it) (currently |now )?supports ([\\p{IsHan}、，, ]+(?:and [\\p{IsHan}]+)?)[.!]?(?: +((?:more|more types) (?:are planned|coming soon)[!.]?))?$").matcher(prepared);
        if(list.matches() && list.group(2).contains(",")) {
            String names=list.group(2).trim().replaceAll(",? +and +|, *", "、");
            return WorkshopLexicon.get("terms.thisMod")+(list.group(1)==null?"":WorkshopLexicon.get("terms.currently"))+WorkshopLexicon.get("terms.supports")+names+"。"+(list.group(3)==null?"":WorkshopLexicon.get("terms.moreComing"));
        }
        String result = model.apply(prepared).trim();
        if (prepared.contains(WorkshopLexicon.get("terms.spikedSlime"))) result=result.replaceAll(WorkshopLexicon.get("terms.spikedSlimePattern"), WorkshopLexicon.get("terms.spikedSlime"));
        if (prepared.contains(WorkshopLexicon.get("terms.calamity")))result=result.replace(WorkshopLexicon.get("terms.cataclysm"),WorkshopLexicon.get("terms.calamity")).replace(WorkshopLexicon.get("terms.disaster"),WorkshopLexicon.get("terms.calamity"));
        if (prepared.contains(WorkshopLexicon.get("terms.motherSlime"))) result=result.replaceAll(WorkshopLexicon.get("terms.motherSlimePattern"), WorkshopLexicon.get("terms.motherSlime"));
        if (input.toLowerCase(Locale.ROOT).contains("pity") && input.toLowerCase(Locale.ROOT).matches("(?s).*(drop|loot|pity system|kill|counter|item).*")) {
            result=result.replaceAll(WorkshopLexicon.get("terms.pityPattern"), WorkshopLexicon.get("terms.pity")).replace(WorkshopLexicon.get("terms.badLuckProtection"), WorkshopLexicon.get("terms.pitySystem"));
        }
        if (title && (result.contains("\n") || BAD_TITLE.matcher(result).find() || result.length() > input.length()*2+8 || result.isEmpty())) return owner + input;
        if (!subject.isEmpty() && !result.equals(input)) {
            result = WRONG_BAR.matcher(result).replaceAll(subject);
        }
        if (METAL.matcher(input).find()) result = result.replaceAll(WorkshopLexicon.get("terms.ingotPattern"), WorkshopLexicon.get("terms.ingotReplacement"));
        if (title && input.toLowerCase(Locale.ROOT).contains("texture pack")) result = result.replace(WorkshopLexicon.get("terms.textureSource"), WorkshopLexicon.get("terms.texturePack"));
        return owner + WorkshopTerraria.normalize(prepared,result);
    }

    static String prompt(String input, boolean title, String context) {
        String subject = bar(input, title ? topic(context) : context);
        String hint = subject.isEmpty() ? "" : WorkshopLexicon.get("terms.barHint") + subject + "。";
        if (HEALTH.matcher(input).find() && MANA.matcher(input).find()) hint = WorkshopLexicon.get("terms.bothBarsHint");
        if (METAL.matcher(input).find()) hint = WorkshopLexicon.get("terms.metalHint");
        if (title) return hint+WorkshopLexicon.get("terms.titlePrompt");
        return WorkshopLexicon.get("terms.textPrompt")+hint+"\n\n";
    }
}
