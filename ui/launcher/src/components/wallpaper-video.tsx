import { useEffect } from 'react';
import { nativeRequest } from '../native/bridge';
import { useLauncher } from '../state/launcher';

export function WallpaperVideo() {
  const { state: { preferences }, notify, setPreferences } = useLauncher();
  useEffect(() => {
    const liquid = preferences.themeStyle === 'liquid';
    if (!liquid) {
      void nativeRequest('wallpaper.material', {regions: [], blur: 0, refraction: 0, dispersion: 0}).catch(() => {});
      return;
    }
    let frame = 0;
    let last = '';
    const measure = () => {
      frame = 0;
      const regions: number[][] = [];
      if (liquid) {
        const viewport = document.documentElement;
        for (const el of document.querySelectorAll('.topbar,.sidebar,.game-dock,.panel,.source-card,.task-card,.control-pack-library,.dialog,.liquid-settings-panel')) {
          const rect = el.getBoundingClientRect();
          if (rect.width <= 0 || rect.height <= 0) continue;
          const clip = el.closest('.page-scroll')?.getBoundingClientRect();
          const top = Math.max(0, rect.top, clip?.top ?? 0), bottom = Math.min(viewport.clientHeight, rect.bottom, clip?.bottom ?? viewport.clientHeight);
          const left = Math.max(0, rect.left), right = Math.min(viewport.clientWidth, rect.right);
          if (bottom <= top || right <= left) continue;
          regions.push([left / viewport.clientWidth, top / viewport.clientHeight, right / viewport.clientWidth, bottom / viewport.clientHeight]);
          if (regions.length === 24) break;
        }
      }
      const params = { regions, blur: liquid ? preferences.liquidBlur : 0, refraction: preferences.liquidRefraction, dispersion: preferences.liquidDispersion };
      const key = JSON.stringify(params);
      if (key !== last) { last = key; void nativeRequest('wallpaper.material', params).catch(() => {}); }
    };
    const schedule = () => { if (!frame) frame = requestAnimationFrame(measure); };
    const observer = new MutationObserver(schedule);
    observer.observe(document.body, {subtree:true,childList:true,attributes:true,attributeFilter:['class','hidden','open']});
    window.addEventListener('resize', schedule); document.addEventListener('scroll', schedule, true);
    schedule();
    return () => { observer.disconnect(); cancelAnimationFrame(frame); window.removeEventListener('resize',schedule); document.removeEventListener('scroll',schedule,true); };
  }, [preferences.themeStyle, preferences.liquidBlur, preferences.liquidRefraction, preferences.liquidDispersion]);
  useEffect(() => {
    let active = true;
    const fail = (message: string) => {
      if (!active) return;
      setPreferences({ background: 'none' });
      notify(message);
    };
    const error = (event: Event) => fail(`系统播放器错误 ${String((event as CustomEvent).detail)}`);
    const firstFrame = () => { if (active) notify('视频背景正在播放'); };
    const play = () => { void nativeRequest('wallpaper.play').catch(e => fail(String(e))); };
    window.addEventListener('launcher:video-frame', firstFrame);
    window.addEventListener('launcher:video-error', error);
    window.addEventListener('launcher:wallpaper-changed', play);
    document.documentElement.classList.add('native-video-visible');
    play();
    return () => {
      active = false;
      document.documentElement.classList.remove('native-video-visible');
      window.removeEventListener('launcher:video-frame', firstFrame);
      window.removeEventListener('launcher:video-error', error);
      window.removeEventListener('launcher:wallpaper-changed', play);
      void nativeRequest('wallpaper.stop').catch(() => {});
    };
  }, [notify, setPreferences]);
  return null;
}
