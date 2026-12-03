import releases from './tml-release-info.json';

const index: Record<string, { preview: boolean; published: string } | undefined> = releases;

export function releaseInfo(version?: string | null) {
  return version ? index[version.trim().replace(/^v/i, '')] : undefined;
}

export function releaseChannel(version: string) {
  const info = releaseInfo(version);
  if (!info) return '发行通道未知';
  return info.preview ? '预览版' : '稳定版';
}
