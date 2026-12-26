import { fileIo as fs } from '@kit.CoreFileKit';
import { CastPreferences } from './CastPreferences';
import { LocalMediaItem } from '../model/CastModels';

function extractDisplayName(uri: string): string {
  const decoded = decodeURIComponent(uri);
  const slashIdx = decoded.lastIndexOf('/');
  const raw = slashIdx >= 0 ? decoded.substring(slashIdx + 1) : decoded;
  const clean = raw.split('?')[0];
  return clean.length > 0 ? clean : '手机媒体';
}

function guessMimeType(name: string): string {
  const lower = name.toLowerCase();
  if (lower.endsWith('.mp4') || lower.endsWith('.m4v')) return 'video/mp4';
  if (lower.endsWith('.webm')) return 'video/webm';
  if (lower.endsWith('.mkv')) return 'video/x-matroska';
  if (lower.endsWith('.mov')) return 'video/quicktime';
  if (lower.endsWith('.gif')) return 'image/gif';
  if (lower.endsWith('.png')) return 'image/png';
  if (lower.endsWith('.webp')) return 'image/webp';
  if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) return 'image/jpeg';
  return 'video/mp4';
}

function stableId(prefix: string, uri: string): string {
  let hash = 0;
  for (let i = 0; i < uri.length; i++) {
    hash = ((hash << 5) - hash + uri.charCodeAt(i)) | 0;
  }
  return `${prefix}_${Math.abs(hash).toString(16)}`;
}

export class MediaRepository {
  private prefs: CastPreferences;
  private cache: Map<string, LocalMediaItem> = new Map<string, LocalMediaItem>();

  constructor(prefs: CastPreferences) {
    this.prefs = prefs;
  }

  private buildItems(prefix: string, uris: Array<string>): Array<LocalMediaItem> {
    const out: Array<LocalMediaItem> = [];
    for (let i = 0; i < uris.length; i++) {
      const uri = uris[i];
      const name = extractDisplayName(uri);
      const id = stableId(prefix, uri);
      let size = 0;
      try {
        const file = fs.openSync(uri, fs.OpenMode.READ_ONLY);
        const stat = fs.statSync(file.fd);
        size = stat.size;
        fs.closeSync(file);
      } catch (_err) {}
      const item = new LocalMediaItem(id, name, uri, guessMimeType(name), size, 0);
      this.cache.set(id, item);
      out.push(item);
    }
    return out;
  }

  listVideos(): Array<LocalMediaItem> {
    return this.buildItems('vid', this.prefs.getVideoUris());
  }

  listWallpapers(): Array<LocalMediaItem> {
    return this.buildItems('wp', this.prefs.getWallpaperUris());
  }

  listVideosJson(): Array<Record<string, Object>> {
    const list = this.listVideos();
    const out: Array<Record<string, Object>> = [];
    for (let i = 0; i < list.length; i++) {
      out.push(list[i].toJsonObject());
    }
    return out;
  }

  listWallpapersJson(): Array<Record<string, Object>> {
    const list = this.listWallpapers();
    const out: Array<Record<string, Object>> = [];
    for (let i = 0; i < list.length; i++) {
      out.push(list[i].toJsonObject());
    }
    return out;
  }

  findById(id: string): LocalMediaItem | null {
    const hit = this.cache.get(id);
    if (hit) return hit;
    this.listVideos();
    this.listWallpapers();
    return this.cache.get(id) ?? null;
  }
}
