const SHARE_PREFIX = 'TMLP1:';
const MOD_ID_RE = /^[A-Za-z0-9_]+$/;
const MAX_MODS = 200;
const MAX_NAME_LEN = 80;

export interface SharedModpack {
  name: string;
  mods: string[];
}

function toBase64Url(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

function fromBase64Url(encoded: string): Uint8Array {
  const padded = encoded.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (encoded.length % 4)) % 4);
  const binary = atob(padded);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}

export function encodeModpackShareCode(pack: SharedModpack): string {
  const name = pack.name.trim().slice(0, MAX_NAME_LEN);
  if (!name) throw new Error('模组包名称或清单无效');
  const mods = [...new Set(pack.mods.map((m) => m.trim()).filter(Boolean))];
  if (mods.length === 0 || mods.length > MAX_MODS || !mods.every((id) => MOD_ID_RE.test(id))) {
    throw new Error('模组包名称或清单无效');
  }
  const json = JSON.stringify({ n: name, m: mods });
  const bytes = new TextEncoder().encode(json);
  return `${SHARE_PREFIX}${toBase64Url(bytes)}`;
}

export function decodeModpackShareCode(input: string): SharedModpack {
  const trimmed = input.trim();
  if (!trimmed) throw new Error('请输入有效的模组包分享码');

  let parsed: unknown;
  if (trimmed.startsWith(SHARE_PREFIX)) {
    try {
      const bytes = fromBase64Url(trimmed.slice(SHARE_PREFIX.length).replace(/\s+/g, ''));
      parsed = JSON.parse(new TextDecoder().decode(bytes));
    } catch {
      throw new Error('分享码格式无效或已损坏');
    }
  } else if (trimmed.startsWith('[') || trimmed.startsWith('{')) {
    try {
      parsed = JSON.parse(trimmed);
    } catch {
      throw new Error('分享码格式无效或已损坏');
    }
  } else {
    throw new Error('分享码应以 TMLP1: 开头或为模组 JSON 清单');
  }

  let name = 'Shared Modpack';
  let rawMods: unknown;
  if (Array.isArray(parsed)) {
    rawMods = parsed;
  } else if (parsed && typeof parsed === 'object') {
    const obj = parsed as Record<string, unknown>;
    const candidateName = typeof obj.n === 'string' ? obj.n : typeof obj.name === 'string' ? obj.name : '';
    if (candidateName.trim()) name = candidateName.trim().slice(0, MAX_NAME_LEN);
    rawMods = obj.m ?? obj.mods;
  }

  if (!Array.isArray(rawMods)) throw new Error('分享码缺少模组清单');
  const mods = [...new Set(rawMods.filter((item): item is string => typeof item === 'string').map((m) => m.trim()).filter(Boolean))];
  if (mods.length === 0 || mods.length > MAX_MODS || !mods.every((id) => MOD_ID_RE.test(id))) {
    throw new Error('模组包名称或清单无效');
  }

  return { name, mods };
}
