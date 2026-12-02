import { createContext, useContext, useLayoutEffect, useMemo, type ReactNode } from 'react';
import english from './en';
import russianMessages from './ru.json';
import { translateNativeDetail } from './en-native';

const russian: Record<string, string> = russianMessages;
export type LauncherLocale = 'zh-CN' | 'en' | 'ru';
export type LanguagePreference = 'system' | LauncherLocale;
type Values = Readonly<Record<string, string | number | boolean | null | undefined>>;

export function isLanguagePreference(value: unknown): value is LanguagePreference {
  return value === 'system' || value === 'zh-CN' || value === 'en' || value === 'ru';
}

export function resolveLocale(
  preference: LanguagePreference,
  languages: readonly string[],
): LauncherLocale {
  if (preference !== 'system') return preference;
  for (const language of languages) {
    const base = language.split('-')[0]?.toLowerCase();
    if (base === 'zh') return 'zh-CN';
    if (base === 'en') return 'en';
    if (base === 'ru') return 'ru';
  }
  return 'en';
}

function createTranslation(locale: LauncherLocale) {
  return {
    locale,
    t(source: string, values?: Values): string {
      const overrides = locale === 'ru' ? russian : undefined;
      let message = source;
      if (overrides && Object.hasOwn(overrides, source) && overrides[source]) message = overrides[source];
      else if (locale !== 'zh-CN') {
        message = Object.hasOwn(english, source) ? english[source] : translateNativeDetail(source, overrides);
      }
      return values
        ? message.replace(/\{([A-Za-z]\w*)\}/g, (placeholder, name: string) =>
            Object.hasOwn(values, name) ? String(values[name] ?? '') : placeholder,
          )
        : message;
    },
  };
}

const TranslationContext = createContext(createTranslation('zh-CN'));

export function TranslationProvider({
  locale,
  children,
}: {
  locale: LauncherLocale;
  children: ReactNode;
}) {
  const translation = useMemo(() => createTranslation(locale), [locale]);
  useLayoutEffect(() => {
    document.documentElement.lang = locale;
  }, [locale]);
  return <TranslationContext.Provider value={translation}>{children}</TranslationContext.Provider>;
}

export function useTranslation() {
  return useContext(TranslationContext);
}
