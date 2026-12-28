import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
export const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const source = path.resolve(process.env.FILM_TIZEN_SOURCE_DIR || path.join(root, '../../HDfilmCehennemi/kaynakkod'));
export const appSource = path.join(source, 'deneme');
export const out = path.join(root, 'tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama');
export function read(relative) { return fs.readFileSync(path.join(appSource, relative), 'utf8'); }
export function write(file, value) { fs.mkdirSync(path.dirname(file), { recursive: true }); fs.writeFileSync(file, value); }
