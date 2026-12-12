#!/usr/bin/env node
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

/**
 * FurHub mock server — 零依赖，node 内置模块。
 *
 *   node tools/mock-server.mjs            # 端口 8788，静态服务 assets/web + 全量 /api mock
 *   PORT=9000 node tools/mock-server.mjs  # 自定义端口
 *   MOCK_DELAY=0 node tools/mock-server.mjs
 *
 * 静态目录: app/src/main/assets/web
 * 图片占位: /img?s=<site>&u=<encoded>  → 本地生成 SVG（不依赖外网）
 * 状态: config / favorites / history / auth 持久化在 /tmp/furhub-mock-state.json
 * 重置: POST /api/_reset
 */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..');
const WEB_ROOT = path.join(ROOT, 'app/src/main/assets/web');
const STATE_FILE = process.env.MOCK_STATE || '/tmp/furhub-mock-state.json';
const PORT = Number(process.env.PORT || 8788);
const DELAY = process.env.MOCK_DELAY != null ? Number(process.env.MOCK_DELAY) : 120;

const MIME = {
  '.html': 'text/html; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.jpg': 'image/jpeg', '.webp': 'image/webp',
  '.woff2': 'font/woff2', '.ico': 'image/x-icon', '.txt': 'text/plain; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
};

/* ═════════════════════════════ 基础工具 ═════════════════════════════ */
const now = () => Date.now();
const hashStr = (s) => { let h = 2166136261; for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); } return h >>> 0; };
function mulberry32(seed) {
  let a = seed >>> 0;
  return function () {
    a |= 0; a = (a + 0x6D2B79F5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const pick = (r, arr) => arr[Math.floor(r() * arr.length) % arr.length];
const int = (r, a, b) => a + Math.floor(r() * (b - a + 1));
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const sleep = (ms) => new Promise((res) => setTimeout(res, ms));
const json = (res, code, obj) => {
  const body = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Access-Control-Allow-Origin': '*', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
};
const err = (res, code, error, message) => json(res, code, { error, message });

/* ═════════════════════════════ 站点定义 ═════════════════════════════ */
const SITES = [
  { id: 'e621', name: 'e621', color: '#4f9cf9', caps: ['SEARCH', 'HOT', 'NEW', 'TOP', 'ARTIST', 'TAGS', 'FAVORITES'], loginModes: ['apikey'], requiresAuthForNsfw: true, notes: 'Furry 图片板 · 官方 JSON API' },
  { id: 'furaffinity', name: 'FurAffinity', color: '#ff7b2e', caps: ['SEARCH', 'HOT', 'NEW', 'TOP', 'ARTIST', 'NOVEL', 'TAGS', 'FOLLOWING', 'FAVORITES'], loginModes: ['cookie'], requiresAuthForNsfw: false, notes: '最大的兽人艺术社区 · FAExport' },
  { id: 'furbooru', name: 'Furbooru', color: '#b06bff', caps: ['SEARCH', 'HOT', 'NEW', 'TOP', 'ARTIST', 'TAGS', 'FAVORITES'], loginModes: [], requiresAuthForNsfw: false, notes: 'Philomena 图片站' },
  { id: 'pixiv', name: 'Pixiv', color: '#0aa7ff', caps: ['SEARCH', 'HOT', 'NEW', 'TOP', 'ARTIST', 'NOVEL', 'FOLLOWING', 'FAVORITES'], loginModes: ['cookie'], requiresAuthForNsfw: true, notes: '日本插画社区 · 匿名仅 SFW' },
  { id: 'inkbunny', name: 'Inkbunny', color: '#3ddc84', caps: ['SEARCH', 'HOT', 'NEW', 'ARTIST', 'NOVEL', 'FOLLOWING', 'FAVORITES'], loginModes: ['password'], requiresAuthForNsfw: true, notes: '兽圈艺术与小说 · 官方 API' },
  { id: 'sofurry', name: 'SoFurry', color: '#ff5c8a', caps: ['SEARCH', 'NEW', 'NOVEL'], loginModes: ['password'], requiresAuthForNsfw: false, notes: '主打小说的兽人社区' },
  { id: 'rule34', name: 'Rule 34', color: '#c0392b', caps: ['SEARCH', 'HOT', 'NEW', 'TOP', 'ARTIST', 'TAGS', 'APIKEY'], loginModes: ['apikey'], requiresAuthForNsfw: true, notes: '需要 rule34.xxx 的 user_id + API Key（网站 Account → Options）' },
];
const SITE_MAP = Object.fromEntries(SITES.map((s) => [s.id, s]));
const R34_NEED_KEY = 'Rule 34 需要 API Key：请填写 user_id + API Key（网站 Account → Options 获取）';
const rule34Locked = (siteId) => siteId === 'rule34' && !STATE.authStatus?.rule34?.loggedIn;

/* ═════════════════════════════ 素材池 ═════════════════════════════ */
const TAG_POOL = {
  common: ['anthro', 'furry', 'kemono', 'solo', 'digital_media_(artwork)', 'detailed_background', 'blue_eyes', 'cute', 'portrait', 'fanart', 'original_character'],
  zh: ['兽人', '狐狸', '原创', '插画', '赛博朋克', '夜景'],
  rating: ['safe', 'safe', 'sfw', 'nsfw', 'explicit', 'questionable'],
  e621: ['canine', 'fox', 'wolf', 'dragon', 'husky', 'male', 'female', 'feral', 'anthro', 'digital_media_(artwork)', 'night', 'neon', 'glowing', 'landscape', 'fur', 'tail', 'ears', 'smile', 'clothed', 'nude'],
  furaffinity: ['fox', 'wolf', 'dragon', 'kitsune', 'anthro', 'digital', 'watercolor', 'sketch', 'comic', 'landscape', 'portrait', 'male', 'female', 'solo', 'cel_shading'],
  furbooru: ['pony', 'griffon', 'changeling', 'anthro', 'digital', 'vector', 'cute', 'friendship', 'oc', 'background'],
  pixiv: ['オリジナル', '獣人', 'ケモノ', 'イラスト', '男の子', '女の子', '風景', '中原中也', '創作', 'ふわふわ'],
  inkbunny: ['dragon', 'scalie', 'anthro', 'male', 'female', 'story', 'comic_page', 'colored', 'background', 'furry'],
  rule34: ['anthro', 'furry', 'canine', 'dragon', 'male', 'female', 'solo', 'digital_media_(artwork)', 'pokemon', 'big_breasts'],
  sofurry: ['wolf', 'story', 'romance', 'adventure', 'anthro', 'novel', 'drama', 'friendship', 'magic'],
};
const AUTHORS = {
  e621: [['KemoWolf', 'KemoWolf'], ['FrostByte', 'frostbyte'], ['NyxScale', 'nyxscale'], ['Rivet', 'rivetcat'], ['SilverHorizon', 'silverhorizon'], ['雪狐Stella', 'stella_snowfox']],
  furaffinity: [['AuroraFox', 'aurorafox'], ['TalonRyu', 'talonryu'], ['MoonlitPaws', 'moonlitpaws'], ['KibaTheWolf', 'kibathewolf'], ['星野Lumo', 'hoshino_lumo'], ['PaintedHare', 'paintedhare']],
  furbooru: [['PastelPrance', 'pastelprance'], ['BitHorse', 'bithorse'], ['GlitterMoth', 'glittermoth'], ['QuillPony', 'quillpony']],
  pixiv: [['月夜の獣', 'tsukiyo_no_kemono'], ['雨宮 そら', 'amamiya_sora'], ['Kemono Club', 'kemonoclub'], ['白磁 しろ', 'shiro_jiki']],
  inkbunny: [['EmberWing', 'emberwing'], ['CinderClaw', 'cinderclaw'], ['VoidSong', 'voidsong'], ['沙丘Dune', 'dune_tales']],
  sofurry: [['LanternKeeper', 'lanternkeeper'], ['雾港旅人', 'foggyharbor'], ['RavenQuill', 'ravenquill'], ['潮汐Tide', 'tidewalker']],
  rule34: [['R34Artist', 'r34artist'], ['KnottyPaws', 'knottypaws'], ['MegaWolf', 'megawolf'], ['SableFluff', 'sablefluff']],
};
const TITLES = [
  'Neon Prowl', '午夜霓虹', 'Aurora Chase', '月下独行', 'Glass Garden', '琥珀色的梦',
  'Static Bloom', '星尘回响', 'Velvet Sky', '雨夜咖啡馆', 'Signal Lost', '雾中灯塔',
  'Paper Wings', '最后的信使', 'Cinder & Snow', '雪原漫游者', 'Hollow Moon', '潮汐之森',
  'Electric Paws', '赛博兽人：回声', 'Velvet Circuit', '云端牧场', 'Quiet Thunder', '狐狸与星图',
];
const EXCERPTS = [
  '夜色像一层薄薄的丝绒，覆盖在旧城区的屋顶上。他沿着霓虹灯的边缘走着，尾巴在风里划出柔软的弧线。',
  'The rain had stopped an hour ago, but the streets still carried its shine. Somewhere above, a lantern flickered — and the chase began.',
  '她在画布上落下最后一笔时，窗外的城市刚好亮起第一盏灯。',
  'Every scar carried a story, and tonight the old wolf was ready to tell his.',
  '传说中，银河的尽头住着会写字的兽。它们把故事写在风里，等有心人拾起。',
  'The signal came from three light-years away, and it was still warm.',
];
const DESC_HTML = (name) => `<p><strong>${name}</strong> 的新作，使用了大量体积光与霓虹反光，笔触柔和。</p><p>附注：本作品为原创角色，请勿盗用。创作耗时约 14 小时，使用 Procreate + Photoshop 后期调色。</p><p>喜欢的话可以去原站点赞收藏，支持创作者。<br>Commissions are open — see profile for details.</p>`;
const COMMENT_POOL = [
  ['MossyOtter', '这个光感太绝了，尾巴的渐变做得特别舒服！'],
  ['TinyComet', 'The atmosphere here is unreal. Saving this to my inspiration folder.'],
  ['雾都狐狸', '配色好温柔，已经设成壁纸了。'],
  ['Bramble', 'love the lighting!! how do you do your rim light?'],
  ['NyxScale', '构图太稳了，前景那几笔高光点睛。'],
  ['PixelPaw', '第一次刷到你的作品，狠狠关注了。'],
  ['Kito', 'The eyes carry so much emotion. Beautiful work.'],
  ['星野Lumo', '线稿干净，色块又很松弛，学到了。'],
];
const HOT_TAGS = ['fox', 'dragon', 'anthro', 'kemono', 'wolf', '兽人', 'オリジナル', 'oc', 'neon', 'landscape', 'portrait', 'comic', 'watercolor', 'magic', 'story'];
const TAG_COUNTS = Object.fromEntries([...new Set([...TAG_POOL.e621, ...TAG_POOL.furaffinity, ...TAG_POOL.pixiv, ...HOT_TAGS, ...TAG_POOL.common])].map((t) => [t, int(mulberry32(hashStr(t)), 320, 98000)]));

const AVATAR_URL = (site, name) => `/img?s=${site}&u=${encodeURIComponent(`https://avatars.${site}.example/avatar/${encodeURIComponent(name)}.png?w=96&h=96&seed=${hashStr(name)}`)}`;
const ART_URL = (site, id, kind, w, h, seed) => `/img?s=${site}&u=${encodeURIComponent(`https://cdn.${site}.example/${id}/${kind}.jpg?w=${w}&h=${h}&seed=${seed}`)}`;

/* ═════════════════════════════ 作品生成 ═════════════════════════════ */
const ASPECTS = [[3, 4], [4, 5], [1, 1], [2, 3], [16, 9], [5, 7], [3, 2], [9, 16]];
const RATING_WEIGHTS = [['safe', 0.52], ['questionable', 0.26], ['explicit', 0.22]];

function weightedPick(r, pairs) { let x = r(); for (const [v, w] of pairs) { if (x < w) return v; x -= w; } return pairs[pairs.length - 1][0]; }

function makeAuthor(site, r) {
  const pool = AUTHORS[site.id] || AUTHORS.e621;
  const [name, id] = pick(r, pool);
  return { name, id, url: `https://${site.id}.example/user/${id}`, avatar: AVATAR_URL(site.id, name) };
}

function buildItems(site) {
  const r = mulberry32(hashStr('items:' + site.id));
  const items = [];
  for (let i = 0; i < 280; i++) {
    const id = String(1000 + i);
    const [aw, ah] = pick(r, ASPECTS);
    const W = aw * 220, H = ah * 220;
    const rating = weightedPick(r, RATING_WEIGHTS);
    const author = makeAuthor(site, r);
    const isStory = site.caps.includes('NOVEL') && r() < 0.09;
    const kind = isStory ? 'story' : r() < 0.035 ? 'video' : 'image';
    const tags = [];
    const pool = [...TAG_POOL.common, ...(TAG_POOL[site.id] || [])];
    for (let k = 0; k < 7; k++) tags.push(pick(r, pool));
    tags.push(rating === 'safe' ? pick(r, ['sfw', 'safe']) : rating === 'explicit' ? 'nsfw' : 'questionable');
    const unique = [...new Set(tags)];
    const title = pick(r, TITLES);
    const created = now() - int(r, 1, 60) * 3600e3 - int(r, 0, 20) * 24 * 3600e3;
    const pageCount = kind === 'image' ? (r() < 0.72 ? 1 : int(r, 2, 6)) : 1;
    const item = {
      site: site.id, id,
      url: `https://${site.id}.example/post/${id}`,
      title: title || undefined,
      author,
      thumbnail: ART_URL(site.id, id, 'thumb', Math.round(420 * aw / Math.max(aw, ah)), Math.round(420 * ah / Math.max(aw, ah)), hashStr('t' + site.id + id)),
      preview: ART_URL(site.id, id, 'preview', Math.round(900 * aw / Math.max(aw, ah)), Math.round(900 * ah / Math.max(aw, ah)), hashStr('p' + site.id + id)),
      width: W, height: H,
      rating,
      tags: unique,
      score: int(r, 12, 4800),
      favCount: int(r, 4, 1600),
      commentCount: int(r, 0, 84),
      viewCount: int(r, 300, 98000),
      pageCount,
      createdAt: created,
      kind,
      excerpt: kind === 'story' ? pick(r, EXCERPTS) : undefined,
    };
    if (item.kind === 'story') item.pageCount = 1;
    // 每个站点留一条视频 + 部分作者无头像，方便前端兜底联调
    if (site.id === 'e621' && i === 7) item.kind = 'video';
    if (site.id === 'pixiv' && i === 9) item.kind = 'video';
    if (i % 3 === 0) item.author = { ...item.author, avatar: undefined };
    items.push(item);
  }
  return items;
}

/* ═════════════════════════════ 小说 ═════════════════════════════ */
const novelDefs = [
  {
    site: 'furaffinity', id: 'fa-novel-1', title: 'The Lantern Keeper', authorIndex: 0, lang: 'en',
    tags: ['story', 'fantasy', 'wolf', 'lantern', 'romance', 'novel'],
    chapters: [{ id: 'c1', title: 'Chapter 1 · The Rain' }, { id: 'c2', title: 'Chapter 2 · The Signal' }, { id: 'c3', title: 'Chapter 3 · The Keeper' }],
    paragraphs: [
      ['The rain had stopped an hour ago, but the streets still carried its shine. Somewhere above, a lantern flickered — and the chase began.', '雨停了一个小时，街道上却仍留着它的光泽。头顶某处，一盏灯轻轻晃动——追逐就这样开始了。'],
      ['Kael moved along the rooftops like a shadow with a heartbeat, his paws silent on the wet stone. He had been following the light for three nights without ever getting close. Tonight would be different.', 'Kael 像一个有心跳的影子沿着屋顶移动，爪垫在湿石上悄无声息。他追着那点光已经三个晚上，却从未靠近过。今晚会不一样。'],
      ["The lantern turned a corner and vanished behind a chimney. Kael landed, breath rising in the cold air, and for the first time he noticed the little door beneath the eaves.", '那盏灯转过拐角，消失在烟囱后。Kael 落地，呼出的白气在寒夜里上升，他第一次注意到屋檐下那扇小门。'],
      ['It was painted blue — a blue so deep it seemed to drink the night. A brass plate bore a single line of script: "For those who still carry a light."', '门是蓝色的——一种深到仿佛能把夜色喝进去的蓝。黄铜门牌上刻着一行字：“献给仍然提着灯的人。”'],
      ['He opened it. Warmth fell over him like a blanket, and the keeper looked up from her desk. She was a fox with fur the color of old paper and eyes that had watched a thousand storms.', '他推开门。暖意像毯子一样盖下来，守灯人从书桌后抬起头。那是一只毛色如旧纸的狐狸，眼里装着看过一千场风暴的平静。'],
      ['"You are late," she said, as if he were a letter. "Three nights late."', '“你来晚了，”她说，仿佛在说一封信，“晚了三个晚上。”'],
      ['Kael did not ask how she knew. He sat down, and the lantern between them burned without smoke, and he told her everything: the city, the noise, the small light he had been trying to protect.', 'Kael 没有问她是如何知道的。他坐下来，两人之间的灯燃着却没有烟，他把一切都告诉了她：城市、噪音、那点他一直试图守护的小光。'],
      ['She listened the way the sea listens to rain — completely, and without judgment. When he finished, she placed a small brass key in his palm.', '她听的样子，像海在听雨——全然接纳，不作评判。他说完时，她把一枚小小的黄铜钥匙放进他的掌心。'],
      ['"The light was never yours to protect," she said softly. "It was waiting for you to take it home."', '“那点光从来不是要你去守护的，”她轻声说，“它一直在等你把它带回家。”'],
      ['Outside, the city was waking. Kael walked into the silver morning carrying the lantern, and for the first time in years he did not feel alone.', '外面，城市正在醒来。Kael 提着灯走进银色的清晨，多年来第一次，他不再觉得孤单。'],
    ],
  },
  {
    site: 'furaffinity', id: 'fa-novel-2', title: '冬日电车', authorIndex: 4, lang: 'zh',
    tags: ['story', '日常', '治愈', '冬天', '狐狸'],
    paragraphs: [
      ['下雪的那天，我坐上了那班从未准点的电车。车窗上结着薄冰花，像谁用指尖画下的一片森林。'],
      ['车厢里只有三个人。戴红围巾的狐狸在读一本旧书，书页翻动的声音比暖气还让人安心。'],
      ['我在第七站下车，雪已经埋住了站台边沿。远处有人朝我挥手，围巾很红，像一盏在冬天里走路的灯。'],
      ['那天我们沿着结冰的河走了很久，谁也没有提起分别的事。'],
      ['后来我常常想，如果那天电车准点，我大概会错过整个冬天。'],
      ['所以现在，我总会提前一站下车，慢慢地走回去。'],
    ],
  },
  {
    site: 'inkbunny', id: 'ib-novel-1', title: 'The Emberwing Pact', authorIndex: 0, lang: 'en',
    tags: ['story', 'dragon', 'adventure', 'magic', 'novel'],
    chapters: [{ id: 'c1', title: 'I · The Nest' }, { id: 'c2', title: 'II · The Pact' }],
    paragraphs: [
      ['The mountain had been sleeping for eight hundred years, and Ember was the first dragon to notice it was not sleeping anymore.', '那座山已经沉睡八百年，而 Ember 是第一头发现它不再沉睡的龙。'],
      ['She felt it in her scales before she felt it in the air: a slow, patient heartbeat beneath the snow, older than language.', '她先在鳞片上感到它，然后才在空气里感到：雪层之下，一颗缓慢而耐心的心跳，比语言更古老。'],
      ['Her clan had fought the mountain once, in the time before songs. The stories said the mountain remembered, and that memory had teeth.', '她的部族曾在歌谣诞生之前与那座山一战。传说山记得一切，而记忆是有牙齿的。'],
      ['So when the emissary came — a small fox wrapped in three scarves, carrying a lantern that was not burning — Ember did not eat him. She was too curious for that.', '所以当使者到来时——一只裹着三条围巾的狐狸，提着一盏没有点燃的灯——Ember 没有吃他。她太好奇了。'],
      ['"The mountain wants to be spoken to," the fox said. "Not fought. Spoken to. There is a difference, and it is the only thing keeping your valley alive."', '“山想要的是被诉说，”狐狸说，“不是被征服。这两者不同，而正是这点差别让你的山谷还活着。”'],
      ['Ember laughed, and the laugh started an avalanche three peaks away.', 'Ember 笑了，那笑声在三个山峰之外引发了一场雪崩。'],
      ['Then she folded her wings, and followed the fox down into the valley, and became the first dragon in eight hundred years to knock on a mountain.', '然后她收拢双翼，跟着狐狸下山谷，成为八百年来第一头去敲山门的龙。'],
      ['She was still laughing when the stone opened. But this time, everything nearby listened.', '石门开启时她仍在笑。但这一次，附近的一切都在倾听。'],
    ],
  },
  {
    site: 'inkbunny', id: 'ib-novel-2', title: '星尘与海', authorIndex: 3, lang: 'zh',
    tags: ['story', '星海', '治愈', '原创'],
    paragraphs: [
      ['灯塔第七次熄灭的时候，海面上浮起了细碎的星光。'],
      ['老水手说那是沉船的眼睛，年轻的渔夫说那是鱼群的鳞。只有我知道，那是天上落下来的信。'],
      ['每一颗星都会在退潮时留下一个句子，我蹲在礁石上，用铅笔把它们抄进随身的小本子。'],
      ['整整一个夏天，我收集了四百多句话。它们连起来，是一封很长的信，收信人写着“还在等的人”。'],
      ['秋天来的时候，海面终于安静下来。我把本子放进玻璃瓶，重新推回海里。'],
      ['因为我已经不再等了。我想，也许这就是那封信想告诉我的事。'],
    ],
  },
  {
    site: 'pixiv', id: 'px-novel-1', title: '月下の獣', authorIndex: 0, lang: 'ja',
    tags: ['小説', '獣人', 'ファンタジー', '月', 'オリジナル'],
    paragraphs: [
      ['月が昇るたびに、彼は森の奥へと歩いていく。誰にも見えない道を、迷わずに。', '每当月亮升起，他都会走向森林深处。那条谁也看不见的路，他从不迷路。'],
      ['村の人々は彼を「月の獣」と呼んだ。けれど彼は、ただの毛皮を持つ旅人だった。', '村里的人称他为“月之兽”。可他只是个披着毛皮的旅人罢了。'],
      ['その夜、森の奥で一匹の狐が待っていた。金色の瞳で、ずっと前から知っていたかのように。', '那晚，森林深处有一只狐狸在等他。金色眼眸，仿佛早已相识。'],
      ['「遅かったね」と狐は言った。声は風のように柔らかかった。', '“你来晚了呀。”狐狸说。声音像风一样柔软。'],
      ['彼は笑った。何年ぶりだろう、こんなに静かな夜は。', '他笑了。这样的静夜，已经多少年没有过了呢。'],
      ['月が雲に隠れるまで、二匹は何も話さなかった。それで十分だった。', '直到月亮隐入云层，他们什么也没说。这样便足够了。'],
      ['夜明け、彼は村へ戻った。誰も彼が森で何を見たか知らない。', '黎明时分，他回到村子。没有人知道他在森林里看见了什么。'],
      ['けれど彼の足跡は、翌朝まで月明かりのように光っていた。', '但他的足迹像月光一样，一直亮到第二天清晨。'],
    ],
  },
  {
    site: 'pixiv', id: 'px-novel-2', title: '雨の日のキツネ', authorIndex: 1, lang: 'ja',
    tags: ['日記', 'ケモノ', '雨', '短編'],
    paragraphs: [
      ['雨の日は、決まってあのキツネのことを思い出す。', '下雨的日子，我总会想起那只狐狸。'],
      ['濡れた地面に映るネオン、鳴りやまない雨音、そして傘を半分だけ貸してくれた手。', '湿漉漉的地面映着霓虹，雨声不止，还有那只递给我半把伞的手。'],
      ['あの日、私たちは言葉を交わさなかった。必要なかったのだ。', '那天我们没有说话。因为并不需要。'],
      ['今でも雨が降ると、傘が二本あるのに、一本しか使わない。', '如今下雨时，明明有两把伞，我却只用一把。'],
      ['そのくらいには、あの日が好きだった。', '大概就是那么喜欢那一天。'],
    ],
  },
  {
    site: 'sofurry', id: 'sf-novel-1', title: '潮汐图书馆', authorIndex: 0, lang: 'zh',
    tags: ['story', '奇幻', '图书馆', 'wolf'],
    chapters: [{ id: 'c1', title: '第一章 · 涨潮' }, { id: 'c2', title: '第二章 · 书页' }, { id: 'c3', title: '第三章 · 退潮' }],
    paragraphs: [
      ['图书馆在第三次涨潮时打开了门。海水顺着台阶往上爬，却始终没有漫过门槛，像遵守一个很旧的约定。'],
      ['我是那里的管理员，也是唯一的读者。每天傍晚，我把被潮气打湿的书页摊在窗边，让落日把它们烘干。'],
      ['有些书会在夜里说话。它们用很轻的声音，讲述那些从未被写下的故事。'],
      ['我学会了在书页的空白处记下它们，一个字一个字，像在收集海边的贝壳。'],
      ['第七年的冬天，一个湿漉漉的旅人敲开了门。他说他在找一本只写了一半的书，书里有一个还在等他的人。'],
      ['我把他带到最里面那排书架，抽出那本扉页上画着月亮的书。'],
      ['他读了一整夜。天亮时，书页的空白处多了一行字，字迹和他的一模一样。'],
      ['后来他留了下来，图书馆多了第二位管理员。潮水每年依旧准时上门，像个礼貌的客人。'],
    ],
  },
  {
    site: 'sofurry', id: 'sf-novel-2', title: '雾港来信', authorIndex: 1, lang: 'zh',
    tags: ['story', '书信', '雾港', 'drama'],
    paragraphs: [
      ['雾港每年有三百天被雾笼罩。剩下那六十五天，人们用来写信。'],
      ['我在邮局工作，负责把退不回的信件放进阁楼。那年冬天，阁楼里积了至少三千封写给“远方”的信。'],
      ['其中有一封，地址栏只画了一艘小船。按规定它该被退回，可我鬼使神差地把它留了下来。'],
      ['信里写：如果你收到这封信，说明雾终于散了。请告诉我，海的那一边，是不是也有灯塔。'],
      ['我没有回信。但我开始在每天下班后，去灯塔坐一会儿。'],
      ['第三年春天，一个陌生人走进邮局，问有没有人收到过一艘小船。'],
      ['我说，有。然后我指了指窗外——雾散了，灯塔的光正落在港口。'],
    ],
  },
];

const TR = new Map();
for (const n of novelDefs) for (const [en, zh] of n.paragraphs) TR.set(en, zh);

function buildNovels() {
  return novelDefs.map((n, idx) => {
    const site = SITE_MAP[n.site];
    const r = mulberry32(hashStr('novel:' + n.id));
    const [name, aid] = AUTHORS[n.site][n.authorIndex % AUTHORS[n.site].length];
    const content = n.paragraphs.map((p) => p[0]).join('\n\n');
    const coverW = 720, coverH = 960;
    const item = {
      site: n.site, id: n.id, url: `https://${n.site}.example/story/${n.id}`,
      title: n.title, author: { name, id: aid, url: `https://${n.site}.example/user/${aid}`, avatar: AVATAR_URL(n.site, name) },
      thumbnail: ART_URL(n.site, n.id, 'thumb', 420, 560, hashStr('tn' + n.id)),
      preview: ART_URL(n.site, n.id, 'preview', coverW, coverH, hashStr('pn' + n.id)),
      width: coverW, height: coverH,
      rating: 'safe', tags: n.tags, score: int(r, 120, 2400), favCount: int(r, 30, 980),
      commentCount: int(r, 2, 60), viewCount: int(r, 800, 42000), pageCount: 1,
      createdAt: now() - int(r, 1, 30) * 24 * 3600e3, kind: 'story',
      excerpt: n.paragraphs[0][0].replace(/\n/g, ' ').slice(0, 90) + '…',
    };
    return {
      site: n.site, id: n.id, title: n.title,
      author: item.author, cover: item.preview, content, tags: n.tags,
      createdAt: item.createdAt, url: item.url, chapters: n.chapters, _item: item,
    };
  });
}

/* ═════════════════════════════ 数据实例 ═════════════════════════════ */
const ITEMS = Object.fromEntries(SITES.map((s) => [s.id, buildItems(s)]));
const NOVELS = buildNovels();
const NOVEL_ITEMS = NOVELS.map((n) => n._item);

function findItem(site, id) {
  if (!SITE_MAP[site]) return null;
  return ITEMS[site].find((x) => x.id === id) || NOVEL_ITEMS.find((x) => x.site === site && x.id === id) || null;
}

function relTime(ms) {
  const d = now() - ms;
  if (d < 60e3) return '刚刚';
  if (d < 3600e3) return `${Math.floor(d / 60e3)} 分钟前`;
  if (d < 24 * 3600e3) return `${Math.floor(d / 3600e3)} 小时前`;
  if (d < 30 * 24 * 3600e3) return `${Math.floor(d / 86400e3)} 天前`;
  return new Date(ms).toLocaleDateString('zh-CN');
}

/* ═════════════════════════════ 状态 ═════════════════════════════ */
const DEFAULT_CONFIG = {
  enabledSites: SITES.map((s) => s.id),
  showNsfw: true,
  blurNsfw: false,
  furryOnly: true,
  blacklistTags: [],
  theme: 'dark',
  accent: '#22d3ee',
  targetLang: 'zh-CN',
  readerFontScale: 1,
  auth: {
    furaffinity: { cookie: 'a=mock-session; b=mock-session-2', displayName: 'AuroraFox' },
    pixiv: { cookie: 'PHPSESSID=mock-pixiv-session', displayName: '月夜の獣' },
  },
  aiProviders: [
    { id: 'deepseek', name: 'DeepSeek', style: 'openai', baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat', apiKey: 'sk-mock-deepseek' },
    { id: 'openai', name: 'OpenAI', style: 'openai', baseUrl: 'https://api.openai.com/v1', model: 'gpt-4o-mini', apiKey: '' },
    { id: 'claude', name: 'Claude', style: 'anthropic', baseUrl: 'https://api.anthropic.com/v1', model: 'claude-3-5-sonnet', apiKey: 'sk-ant-mock' },
  ],
  activeProviderId: 'deepseek',
  imageQuality: 'thumb',
};

function defaultState() {
  const favIds = ['furaffinity:1004', 'furaffinity:1011', 'pixiv:1007', 'inkbunny:1002', 'e621:1015', 'furbooru:1003'];
  const favorites = favIds.map((k) => { const [s, i] = k.split(':'); return findItem(s, i); }).filter(Boolean);
  const histIds = ['e621:1001', 'furaffinity:1002', 'pixiv:1005', 'inkbunny:1008', 'sofurry:1003', 'furaffinity:fa-novel-1'];
  const history = histIds.map((k, idx) => { const [s, i] = k.split(':'); const it = findItem(s, i); return it ? { item: it, viewedAt: now() - idx * 3.4 * 3600e3 } : null; }).filter(Boolean);
  const authStatus = {};
  for (const s of SITES) {
    const a = DEFAULT_CONFIG.auth[s.id];
    authStatus[s.id] = a ? { loggedIn: true, displayName: a.displayName, mode: s.loginModes[0] } : { loggedIn: false };
  }
  return { config: structuredClone(DEFAULT_CONFIG), favorites, history, authStatus, actions: {} };
}

let STATE = defaultState();
try {
  if (fs.existsSync(STATE_FILE)) {
    const saved = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'));
    STATE = { ...defaultState(), ...saved, config: { ...structuredClone(DEFAULT_CONFIG), ...(saved.config || {}) } };
  }
} catch { /* ignore corrupt state */ }

let saveTimer = null;
function saveState() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => { try { fs.writeFileSync(STATE_FILE, JSON.stringify(STATE)); } catch { /* noop */ } }, 250);
}

/* ═════════════════════════════ 分页/筛选 ═════════════════════════════ */
function sortItems(items, mode, period) {
  const cutoff = { day: 24 * 3600e3, week: 7 * 24 * 3600e3, month: 30 * 24 * 3600e3, all: 0 }[period] || 0;
  let list = items;
  if (period && period !== 'all') list = list.filter((i) => now() - (i.createdAt || 0) <= cutoff);
  const copy = [...list];
  if (mode === 'new') copy.sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  else if (mode === 'top') copy.sort((a, b) => (b.score || 0) - (a.score || 0));
  else {
    copy.sort((a, b) => {
      const ageH = (now() - (a.createdAt || 0)) / 3600e3;
      const ageH2 = (now() - (b.createdAt || 0)) / 3600e3;
      return ((b.score || 0) + 900) / Math.pow(ageH + 3, 0.62) - ((a.score || 0) + 900) / Math.pow(ageH2 + 3, 0.62);
    });
  }
  return copy;
}

function paginate(items, page, limit) {
  const start = (page - 1) * limit;
  return { items: items.slice(start, start + limit), page, hasMore: start + limit < items.length, total: items.length };
}

function makeSection(site, mode, period, page, limit, tag, errorMsg) {
  if (errorMsg) return { site: site.id, items: [], page, hasMore: false, error: errorMsg };
  if (rule34Locked(site.id)) return { site: site.id, items: [], page, hasMore: false, error: R34_NEED_KEY };
  const cap = mode === 'new' ? 'NEW' : mode === 'top' ? 'TOP' : 'HOT';
  if (!site.caps.includes(cap)) return { site: site.id, items: [], page, hasMore: false, error: `${site.name} 暂不支持${mode === 'top' ? '榜单' : mode === 'new' ? '最新' : '热门'}频道` };
  let list = ITEMS[site.id] || [];
  if (tag) list = list.filter((i) => (i.tags || []).some((t) => t.toLowerCase() === String(tag).toLowerCase()));
  const sorted = sortItems(list, mode, period);
  return { site: site.id, ...paginate(sorted, Number(page) || 1, clamp(Number(limit) || 30, 1, 60)) };
}

function getEnabledSites() {
  const enabled = STATE.config.enabledSites || SITES.map((s) => s.id);
  return SITES.filter((s) => enabled.includes(s.id));
}

function resolveSitesParam(raw) {
  if (!raw || raw === 'all') return getEnabledSites();
  return getEnabledSites().filter((s) => String(raw).split(',').includes(s.id));
}

/* ═════════════════════════════ 翻译 mock ═════════════════════════════ */
const FAKE_ZH = [
  '夜色沿著屋檐慢慢下沉，远处的灯一盏接一盏亮起来，像某种温柔的回应。',
  '他停下脚步，听见风穿过树梢，把未说完的话带向更远的地方。',
  '那一刻，所有喧嚣都退成了背景，只剩下心跳和呼吸的节奏。',
  '她抬起头，看见星星落在水面，碎成一片不会熄灭的光。',
  '故事从来不会真正结束，它只是换了一种方式继续生长。',
  '旧书页翻动的声音在房间里回荡，像潮水轻轻拍打岸边的礁石。',
  '他们在雾里并肩走了很久，谁也没有开口，却都明白对方在想什么。',
  '天快亮了，窗外的天空从深蓝变成淡淡的琥珀色。',
];
function fakeTranslate(text) {
  if (/[\u4e00-\u9fff]/.test(text)) return text;
  const r = mulberry32(hashStr(text));
  const n = Math.max(2, Math.min(4, Math.ceil(text.length / 90)));
  const parts = [];
  for (let i = 0; i < n; i++) parts.push(FAKE_ZH[Math.floor(r() * FAKE_ZH.length)]);
  return parts.join('');
}

/* ═════════════════════════════ /img SVG 占位图 ═════════════════════════════ */
const PALETTES = [
  ['#2b1055', '#7597de', '#ff5f8f'], ['#0f0728', '#1cc8ee', '#c471ff'], ['#241040', '#ff9466', '#ffd166'],
  ['#07131f', '#00d4ff', '#8b5cf6'], ['#2a0e29', '#ff6fb5', '#ffd166'], ['#101a2e', '#4ff0c9', '#5b8cff'],
  ['#1d0b2e', '#f9a8d4', '#a78bfa'], ['#0a2018', '#34d399', '#facc15'], ['#220b12', '#fb7185', '#fda4af'],
];

function svgImage(opts) {
  const { w = 800, h = 1000, seedStr = 'x', site = '', id = '' } = opts;
  const r = mulberry32(hashStr(seedStr));
  const pal = PALETTES[hashStr(seedStr) % PALETTES.length];
  const variant = hashStr(seedStr) % 5;
  const uid = (hashStr(seedStr) % 99991).toString(36);
  const stars = [];
  for (let i = 0; i < 26; i++) stars.push(`<circle cx="${(r() * w).toFixed(0)}" cy="${(r() * h * 0.7).toFixed(0)}" r="${(r() * 1.8 + 0.5).toFixed(1)}" fill="#fff" opacity="${(r() * 0.5 + 0.15).toFixed(2)}"/>`);
  const grad = `<linearGradient id="g${uid}" x1="0" y1="0" x2="0.6" y2="1"><stop offset="0" stop-color="${pal[0]}"/><stop offset="0.55" stop-color="${pal[1]}" stop-opacity=".85"/><stop offset="1" stop-color="${pal[2]}" stop-opacity=".9"/></linearGradient>`;
  const rgrad = `<radialGradient id="r${uid}" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="#fff" stop-opacity=".55"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>`;
  let art = '';
  if (variant === 0) {
    // 霓虹日落 + 透视网格
    const sunY = h * 0.46, sunR = Math.min(w, h) * 0.2;
    art += `<circle cx="${w * 0.5}" cy="${sunY}" r="${sunR}" fill="${pal[2]}" opacity=".9"/>`;
    for (let i = 0; i < 7; i++) art += `<rect x="${w * 0.5 - sunR - 6}" y="${sunY - sunR + i * sunR * 0.3}" width="${sunR * 2 + 12}" height="${sunR * 0.1}" fill="${pal[0]}" opacity=".75"/>`;
    for (let i = 1; i <= 9; i++) art += `<line x1="0" y1="${h * 0.62 + i * i * h * 0.006}" x2="${w}" y2="${h * 0.62 + i * i * h * 0.006}" stroke="${pal[1]}" stroke-opacity=".38" stroke-width="1.2"/>`;
    for (let i = -8; i <= 8; i++) art += `<line x1="${w * 0.5 + i * w * 0.02}" y1="${h * 0.62}" x2="${w * 0.5 + i * w * 0.16}" y2="${h}" stroke="${pal[1]}" stroke-opacity=".3" stroke-width="1.2"/>`;
  } else if (variant === 1) {
    // 极光光斑
    for (let i = 0; i < 4; i++) {
      art += `<ellipse cx="${(r() * w).toFixed(0)}" cy="${(r() * h).toFixed(0)}" rx="${(w * (0.25 + r() * 0.35)).toFixed(0)}" ry="${(h * (0.16 + r() * 0.22)).toFixed(0)}" fill="${[pal[1], pal[2], '#ffffff'][i % 3]}" opacity="${(0.1 + r() * 0.13).toFixed(2)}"/>`;
    }
    art += `<path d="M0 ${h * 0.78} Q ${w * 0.3} ${h * 0.66} ${w * 0.55} ${h * 0.8} T ${w} ${h * 0.74} V ${h} H 0 Z" fill="${pal[0]}" opacity=".85"/>`;
    art += `<path d="M0 ${h * 0.9} Q ${w * 0.4} ${h * 0.8} ${w * 0.7} ${h * 0.93} T ${w} ${h * 0.9} V ${h} H 0 Z" fill="#000" opacity=".45"/>`;
  } else if (variant === 2) {
    // 山峦
    const mk = (y, op, f) => `<path d="M0 ${y + 40} L ${w * 0.18} ${y - 30} L ${w * 0.34} ${y + 10} L ${w * 0.52} ${y - 70 * f} L ${w * 0.72} ${y + 20} L ${w * 0.88} ${y - 40} L ${w} ${y + 10} V ${h} H 0 Z" fill="#05030c" opacity="${op}"/>`;
    art += `<circle cx="${w * 0.76}" cy="${h * 0.22}" r="${w * 0.09}" fill="${pal[2]}" opacity=".9"/>`;
    art += mk(h * 0.52, 0.55, 1) + mk(h * 0.66, 0.8, 0.8) + mk(h * 0.82, 1, 0.6);
    art += `<path d="M${w * 0.52} ${h * 0.42} L ${w * 0.34} ${h * 0.55} L ${w * 0.52} ${h * 0.55} Z" fill="${pal[1]}" opacity=".5"/>`;
  } else if (variant === 3) {
    // 兽爪 + 轨道
    const cx = w * 0.5, cy = h * 0.52, s = Math.min(w, h) * 0.3;
    art += `<circle cx="${cx}" cy="${cy}" r="${s * 1.55}" fill="none" stroke="${pal[1]}" stroke-opacity=".4" stroke-width="1.5" stroke-dasharray="3 9"/>`;
    art += `<circle cx="${cx}" cy="${cy}" r="${s * 1.95}" fill="none" stroke="${pal[2]}" stroke-opacity=".22" stroke-width="1.5"/>`;
    const pad = `<ellipse cx="${cx}" cy="${cy + s * 0.22}" rx="${s * 0.62}" ry="${s * 0.48}" fill="url(#r${uid})"/><ellipse cx="${cx}" cy="${cy + s * 0.22}" rx="${s * 0.62}" ry="${s * 0.48}" fill="${pal[2]}" opacity=".28"/>`;
    const toes = [[-0.62, -0.5], [-0.24, -0.68], [0.24, -0.68], [0.62, -0.5]].map(([dx, dy]) => `<ellipse cx="${cx + dx * s}" cy="${cy + dy * s}" rx="${s * 0.19}" ry="${s * 0.23}" fill="${pal[2]}" opacity=".55"/>`).join('');
    art += pad + toes;
    art += `<circle cx="${cx}" cy="${cy}" r="${s * 0.1}" fill="#fff" opacity=".85"/>`;
  } else {
    // 网点点阵 + 斜带
    art += `<pattern id="hal${uid}" width="16" height="16" patternUnits="userSpaceOnUse"><circle cx="4" cy="4" r="1.6" fill="#fff" opacity=".2"/></pattern>`;
    art += `<rect width="${w}" height="${h}" fill="url(#hal${uid})"/>`;
    art += `<path d="M${-w * 0.1} ${h * 0.62} L ${w * 0.7} ${h * 0.12} L ${w * 1.1} ${h * 0.34} L ${w * 0.3} ${h * 0.86} Z" fill="${pal[2]}" opacity=".3"/>`;
    art += `<path d="M${-w * 0.2} ${h * 0.86} L ${w * 0.55} ${h * 0.4} L ${w * 0.8} ${h * 0.52} L ${w * 0.1} ${h} Z" fill="${pal[1]}" opacity=".22"/>`;
    art += `<circle cx="${w * 0.62}" cy="${h * 0.42}" r="${Math.min(w, h) * 0.17}" fill="none" stroke="${pal[2]}" stroke-width="${Math.max(2, w * 0.006)}" opacity=".8"/>`;
  }
  const label = `${site}${id ? ' · #' + id : ''}`;
  const fs = Math.max(11, Math.round(Math.min(w, h) * 0.026));
  return `<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">
  <defs>${grad}${rgrad}</defs>
  <rect width="${w}" height="${h}" fill="${pal[0]}"/>
  <rect width="${w}" height="${h}" fill="url(#g${uid})"/>
  ${variant === 0 || variant === 1 ? `<g>${stars.join('')}</g>` : ''}
  ${art}
  <rect y="${h * 0.78}" width="${w}" height="${h * 0.22}" fill="url(#gpad${uid})" opacity="0"/>
  <linearGradient id="gpad${uid}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#000" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity=".5"/></linearGradient>
  <rect y="${h * 0.72}" width="${w}" height="${h * 0.28}" fill="url(#gpad${uid})"/>
  <text x="${w * 0.5}" y="${h - fs * 1.4}" text-anchor="middle" font-family="system-ui, sans-serif" font-size="${fs}" letter-spacing="${fs * 0.08}" fill="#fff" fill-opacity=".5">${escapeXml(label)}</text>
  <text x="${w * 0.5}" y="${h - fs * 0.5}" text-anchor="middle" font-family="system-ui, sans-serif" font-size="${fs * 0.72}" fill="#fff" fill-opacity=".28">FurHub mock placeholder</text>
</svg>`;
}

function svgAvatar(opts) {
  const { w = 96, h = 96, seedStr = 'x', name = '' } = opts;
  const pal = PALETTES[hashStr(seedStr) % PALETTES.length];
  const initial = (name || '?').trim().replace(/^[^A-Za-z\u4e00-\u9fff\u3040-\u30ff]+/, '').slice(0, 1).toUpperCase() || '★';
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}"><defs><linearGradient id="a" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${pal[1]}"/><stop offset="1" stop-color="${pal[2]}"/></linearGradient></defs><rect width="${w}" height="${h}" fill="url(#a)"/><circle cx="${w * 0.82}" cy="${h * 0.18}" r="${w * 0.28}" fill="#fff" opacity=".14"/><text x="50%" y="54%" dominant-baseline="middle" text-anchor="middle" font-family="system-ui, sans-serif" font-weight="700" font-size="${w * 0.42}" fill="#fff" fill-opacity=".92">${escapeXml(initial)}</text></svg>`;
}

function escapeXml(s) { return String(s).replace(/[<>&"']/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;' }[c])); }

/* ═════════════════════════════ HTTP ═════════════════════════════ */
function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => { size += c.length; if (size > 4 * 1024 * 1024) { reject(new Error('body too large')); req.destroy(); } chunks.push(c); });
    req.on('end', () => { const raw = Buffer.concat(chunks).toString('utf8'); try { resolve(raw ? JSON.parse(raw) : {}); } catch { reject(new Error('invalid json')); } });
    req.on('error', reject);
  });
}

function serveStatic(req, res, pathname) {
  let filePath = path.join(WEB_ROOT, pathname === '/' ? 'index.html' : pathname);
  if (!filePath.startsWith(WEB_ROOT)) return err(res, 403, 'forbidden', '路径越界');
  if (pathname === '/' || pathname === '') filePath = path.join(WEB_ROOT, 'index.html');
  fs.stat(filePath, (e, st) => {
    if (e || !st.isFile()) {
      if (!path.extname(pathname)) {
        // SPA fallback（hash 路由其实用不到，保险）
        filePath = path.join(WEB_ROOT, 'index.html');
        return fs.readFile(filePath, (e2, buf) => {
          if (e2) return err(res, 404, 'not_found', '资源不存在');
          res.writeHead(200, { 'Content-Type': MIME['.html'], 'Cache-Control': 'no-cache' });
          res.end(buf);
        });
      }
      return err(res, 404, 'not_found', `资源不存在: ${pathname}`);
    }
    const ext = path.extname(filePath).toLowerCase();
    res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream', 'Cache-Control': ext === '.html' ? 'no-cache' : 'public, max-age=300', 'Content-Length': st.size });
    fs.createReadStream(filePath).pipe(res);
  });
}

function handleImg(req, res, urlObj) {
  const site = urlObj.searchParams.get('s') || 'furhub';
  const u = urlObj.searchParams.get('u') || '';
  const hash = hashStr(site + '|' + u);
  let w = 800, h = 1000, name = '';
  try {
    const inner = new URL(u);
    w = clamp(Number(inner.searchParams.get('w')) || 800, 16, 2400);
    h = clamp(Number(inner.searchParams.get('h')) || 1000, 16, 2400);
    const segs = inner.pathname.split('/').filter(Boolean);
    if (segs.includes('avatar')) name = decodeURIComponent(segs[segs.length - 1] || '').replace(/\.\w+$/, '');
    else if (inner.pathname.includes('avatar')) name = segs[1] || '';
    if (/avatar/i.test(inner.pathname)) {
      const svg = svgAvatar({ w: Math.min(w, 512), h: Math.min(h, 512), seedStr: site + '|' + inner.pathname, name });
      res.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'public, max-age=3600' });
      return res.end(svg);
    }
  } catch { /* u 不是合法 URL，使用 hash 尺寸 */ }
  if (urlObj.searchParams.get('w')) w = clamp(Number(urlObj.searchParams.get('w')) || w, 16, 2400);
  if (urlObj.searchParams.get('h')) h = clamp(Number(urlObj.searchParams.get('h')) || h, 16, 2400);
  let id = '';
  try { id = (new URL(u).pathname.split('/').filter(Boolean)[0] || '').slice(0, 16); } catch { /* noop */ }
  const svg = svgImage({ w, h, seedStr: hash.toString(36) + u, site, id });
  res.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'public, max-age=3600', 'ETag': `"i${hash}"`, 'Access-Control-Allow-Origin': '*' });
  res.end(svg);
}

function simulateFailure(urlObj) {
  const fail = urlObj.searchParams.get('_fail');
  if (fail === '1') return { code: 500, error: 'upstream_error', message: '源站暂时不可用（mock 模拟 500）' };
  if (fail === 'offline') return { code: 503, error: 'offline', message: '网络连接失败（mock 模拟断网）' };
  return null;
}

function actionState(siteId, id, item, cur) {
  return {
    site: siteId, id,
    faved: !!cur.faved,
    vote: cur.vote ?? 0,
    favoriteCount: item?.favCount ?? 0,
    score: item?.score ?? 0,
    following: siteId === 'furaffinity' ? !!cur.following : null,
    likeCount: null,
    canFav: true,
    canVote: siteId === 'e621',
    canVoteDown: siteId === 'e621',
    canFollow: siteId === 'furaffinity',
    canLike: false,
  };
}
const LOG_RING = [];
const API = {
  async ping(res) { json(res, 200, { ok: true, version: '0.1.0-mock', mode: 'mock', time: now(), sites: SITES.length }); },

  async sites(res) { json(res, 200, { sites: SITES }); },

  async config(req, res, urlObj, body) {
    if (req.method === 'PUT' || req.method === 'POST') {
      if (!body || typeof body !== 'object') return err(res, 400, 'bad_request', '配置格式错误');
      // 与真实后端一致：auth 只能走 /api/auth/*，PUT config 时保留服务端现有登录态
      const prevAuth = STATE.config.auth;
      STATE.config = { ...STATE.config, ...body, auth: prevAuth };
      for (const [sid, a] of Object.entries(STATE.config.auth || {})) {
        if (!SITE_MAP[sid]) continue;
        if (a?.apiKey || a?.cookie) {
          STATE.authStatus[sid] = { loggedIn: true, displayName: a.displayName || a.username || '已登录', mode: a.apiKey ? 'apikey' : 'cookie' };
        }
      }
      saveState();
      return json(res, 200, { config: STATE.config });
    }
    json(res, 200, { config: STATE.config });
  },

  async feed(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const mode = urlObj.searchParams.get('mode') || 'hot';
    const period = urlObj.searchParams.get('period') || 'week';
    const tag = urlObj.searchParams.get('tag') || '';
    const page = Number(urlObj.searchParams.get('page') || 1);
    const limit = clamp(Number(urlObj.searchParams.get('limit') || 30), 1, 60);
    const sites = resolveSitesParam(urlObj.searchParams.get('site'));
    const sections = sites.map((s) => makeSection(s, mode, period, page, limit, tag));
    json(res, 200, { sections });
  },

  async search(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const q = (urlObj.searchParams.get('q') || '').trim();
    const order = urlObj.searchParams.get('order') || 'relevance';
    const page = Number(urlObj.searchParams.get('page') || 1);
    const limit = clamp(Number(urlObj.searchParams.get('limit') || 24), 1, 48);
    const sites = resolveSitesParam(urlObj.searchParams.get('sites')).filter((s) => s.caps.includes('SEARCH'));
    if (!q) return json(res, 200, { query: q, sections: sites.map((s) => ({ site: s.id, items: [], page, hasMore: false, total: 0 })) });
    const needle = q.toLowerCase();
    const sections = sites.map((site) => {
      if (!site.caps.includes('SEARCH')) return { site: site.id, items: [], page, hasMore: false, error: `${site.name} 不支持搜索` };
      if (rule34Locked(site.id)) return { site: site.id, items: [], page, hasMore: false, error: R34_NEED_KEY };
      let list = [...(ITEMS[site.id] || []), ...NOVEL_ITEMS.filter((n) => n.site === site.id)].filter((it) => {
        const hay = [it.title || '', it.author?.name || '', ...(it.tags || [])].join(' ').toLowerCase();
        return hay.includes(needle);
      });
      if (order === 'new') list.sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
      else if (order === 'popular') list.sort((a, b) => (b.score || 0) - (a.score || 0));
      else list.sort((a, b) => (b.score || 0) - (a.score || 0));
      return { site: site.id, ...paginate(list, page, limit) };
    });
    json(res, 200, { query: q, sections });
  },

  async post(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const site = urlObj.searchParams.get('site');
    const id = urlObj.searchParams.get('id');
    if (id === 'err500') return err(res, 500, 'upstream_error', '源站返回 500，请稍后重试');
    if (id === 'slow') { await sleep(4000); }
    if (rule34Locked(site)) return err(res, 401, 'api_key_required', R34_NEED_KEY);
    const item = findItem(site, id);
    if (!item) return err(res, 404, 'not_found', '作品不存在或已被删除');
    const siteInfo = SITE_MAP[site] || SITES[0];
    const r = mulberry32(hashStr('detail:' + site + id));
    const pageCount = item.kind === 'story' ? 1 : Math.max(1, item.pageCount || 1);
    const images = [];
    for (let p = 1; p <= pageCount; p++) {
      const [aw, ah] = [item.width || 1200, item.height || 1600];
      images.push({
        thumbnail: p === 1 ? item.thumbnail : ART_URL(site, `${id}-${p}`, 'thumb', 420, Math.round(420 * ah / aw), hashStr('dt' + site + id + p)),
        sample: p === 1 ? item.preview : ART_URL(site, `${id}-${p}`, 'preview', 960, Math.round(960 * ah / aw), hashStr('dp' + site + id + p)),
        full: ART_URL(site, `${id}-${p}`, 'full', Math.round(1400 * aw / Math.max(aw, ah)), Math.round(1400 * ah / Math.max(aw, ah)), hashStr('df' + site + id + p)),
        width: Math.round(1400 * aw / Math.max(aw, ah)), height: Math.round(1400 * ah / Math.max(aw, ah)),
      });
    }
    const comments = [];
    const nComments = int(r, 2, 6);
    for (let i = 0; i < nComments; i++) {
      const [cname, ctext] = COMMENT_POOL[(i * 3 + int(r, 0, 7)) % COMMENT_POOL.length];
      comments.push({ id: 'c' + i, author: { name: cname, avatar: AVATAR_URL(site, cname), url: `https://${site}.example/user/${encodeURIComponent(cname)}` }, text: ctext, createdAt: now() - int(r, 1, 40) * 3600e3 });
    }
    const descName = item.author?.name || '这位画师';
    const hostOf = {
      e621: 'https://e621.net/posts/', furaffinity: 'https://www.furaffinity.net/view/',
      furbooru: 'https://furbooru.org/images/', pixiv: 'https://www.pixiv.net/artworks/',
      inkbunny: 'https://inkbunny.net/submission/view/', sofurry: 'https://www.sofurry.com/s/',
      rule34: 'https://rule34.xxx/index.php?page=post&s=view&id=',
    };
    const otherId = /^\d+$/.test(id) ? String(Number(id) + 1) : id;
    const sources = [
      `${hostOf[site] || 'https://example.com/'}${otherId}`,
      `https://x.com/${encodeURIComponent(item.author?.name || 'artist')}/status/1234567890`,
    ];
    let descriptionHtml = DESC_HTML(descName);
    let descriptionText = `${descName} 的新作，使用了大量体积光与霓虹反光，笔触柔和。`;
    // FA 系列链示例：简介里包含 FIRST/PREV/NEXT/END 站内链接 + 1/4 位置
    if (site === 'furaffinity' && id === '1004') {
      const nav = (target, label) => `<a href="https://www.furaffinity.net/view/${target}/">${label}</a>`;
      descriptionHtml = `<p><strong>Chapter 1 / 4</strong></p><p>${nav('1001', 'FIRST')} | ${nav('1003', 'PREV')} | ${nav('1005', 'NEXT')} | ${nav('1008', 'END')}</p><p>这是一篇系列作品的第一章，简介里带有系列导航链接。点上面的按钮或简介里的链接都可以在站内跳转。</p>`;
      descriptionText = 'Chapter 1 / 4 这是一篇系列作品的第一章，简介里带有系列导航链接。';
    }
    const detail = {
      item,
      descriptionHtml,
      descriptionText,
      images,
      sources,
      comments,
    };
    const novel = NOVELS.find((n) => n.site === site && n.id === id);
    if (novel) detail.novel = novel;
    if (item.kind === 'story' && !novel) {
      detail.novel = { site, id, title: item.title || '无题故事', author: item.author, cover: item.preview, content: EXCERPTS.join('\n\n'), tags: item.tags, createdAt: item.createdAt, url: item.url, chapters: [] };
    }
    json(res, 200, { detail });
  },

  async artist(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const site = urlObj.searchParams.get('site');
    const name = urlObj.searchParams.get('name') || '';
    const page = Number(urlObj.searchParams.get('page') || 1);
    const siteInfo = SITE_MAP[site];
    if (!siteInfo) return err(res, 404, 'not_found', '站点不存在');
    if (!siteInfo.caps.includes('ARTIST')) return err(res, 400, 'unsupported', `${siteInfo.name} 暂不支持画师页`);
    if (rule34Locked(site)) return err(res, 401, 'api_key_required', R34_NEED_KEY);
    const list = (ITEMS[site] || []).filter((it) => it.author?.name === name || it.author?.id === name);
    const author = list[0]?.author || makeAuthor(siteInfo, mulberry32(hashStr('artist:' + site + name)));
    const r = mulberry32(hashStr('profile:' + site + name));
    const feed = { site, ...paginate(list, page, 18) };
    json(res, 200, {
      artist: {
        site, author,
        bio: site === 'e621'
          ? `${author.name} 是一位活跃在 e621 的兽人艺术创作者。擅长霓虹光效、角色设计与叙事性插画，偶尔也写长文。thumb #12345 thumb #67890 这是 tag wiki 里混进来的伪链接文本，应该在前端被清理掉，不应该渲染成图片或链接。!!! 这一段故意写得很长，用来测试简介超过 400 字之后的截断与展开交互。约稿请私信，英文/中文都可以。更多作品见个人主页与画廊。创作说明：使用 Procreate 绘制线稿，Photoshop 完成色彩与光影，后期加了一点胶片颗粒。感谢每一个点赞与收藏，也欢迎在评论区交流绘画技巧。这是我的第 ${100 + Math.floor(Math.random() * 900)} 张作品，继续努力中。如果你也在学习绘画，欢迎一起交流：先从结构素描开始，再练习色彩关系，最后研究光影氛围；每天坚持画一张速涂，三个月后会有明显进步。我的常用笔刷与配色已经整理在主页置顶，喜欢的话可以自取。感谢每一位支持原创的观众，你们的点赞与收藏是我持续创作的最大动力，也欢迎在评论区留下你的想法与建议。另外补充一段：我平时也会写一些关于角色设计与世界观构建的短文，感兴趣可以关注合集；近期计划开一次线上摸鱼直播，具体时间会在主页公告。最后再次感谢大家，愿每一份创作都被温柔对待。`
          : `${author.name} 是一位活跃在 ${siteInfo.name} 的兽人艺术创作者。擅长霓虹光效、角色设计与叙事性插画，偶尔也写短文。约稿请私信，英文/中文都可以。`,
        stats: site === 'furaffinity'
          ? { '作品': String(int(r, 120, 1800)), '关注者': String(int(r, 1200, 96000)), '关注': String(int(r, 80, 900)), '注册': `20${int(r, 12, 22)} 年`, '身份': 'Premium', 'uuid': 'a3f1c9d2-8b7e-4c6a-9f21-77e0b5d4c8aa' }
          : { '作品': String(int(r, 120, 1800)), '关注者': String(int(r, 1200, 96000)), '已关注': String(int(r, 80, 900)), '加入时间': `20${int(r, 12, 22)} 年` },
        isFollowing: false,
        feed,
        links: [
          { title: 'Patreon', url: 'https://patreon.example/creator' },
          { title: 'Twitter / X', url: 'https://x.example/creator' },
          { title: '个人主页', url: `https://${site}.example/user/${author.id}` },
        ],
      },
    });
  },

  async novels(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const q = (urlObj.searchParams.get('q') || '').trim().toLowerCase();
    const page = Number(urlObj.searchParams.get('page') || 1);
    const limit = clamp(Number(urlObj.searchParams.get('limit') || 24), 1, 48);
    const sites = resolveSitesParam(urlObj.searchParams.get('site')).filter((s) => s.caps.includes('NOVEL'));
    const sections = sites.map((site) => {
      let list = NOVEL_ITEMS.filter((n) => n.site === site.id);
      if (q) list = list.filter((n) => [n.title || '', n.author?.name || '', ...(n.tags || [])].join(' ').toLowerCase().includes(q));
      list = list.sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
      if (site.id === 'furaffinity') {
        // 模拟真实 FA：不返回 total，但 hasMore=true（前端应显示“2+ 篇 / 继续加载”）
        return { site: site.id, items: page === 1 ? list : [], page, hasMore: page === 1 };
      }
      return { site: site.id, ...paginate(list, page, limit) };
    });
    json(res, 200, { sections });
  },

  async novel(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const site = urlObj.searchParams.get('site');
    const id = urlObj.searchParams.get('id');
    const novel = NOVELS.find((n) => n.site === site && n.id === id);
    if (!novel) {
      const item = findItem(site, id);
      if (!item) return err(res, 404, 'not_found', '小说不存在');
      return json(res, 200, { novel: { site, id, title: item.title, author: item.author, cover: item.preview, content: EXCERPTS.join('\n\n') + '\n\n' + EXCERPTS.reverse().join('\n\n'), tags: item.tags, createdAt: item.createdAt, url: item.url, chapters: [] } });
    }
    const { _item, ...rest } = novel;
    json(res, 200, { novel: rest });
  },

  async tags(req, res, urlObj) {
    const q = (urlObj.searchParams.get('q') || '').toLowerCase();
    // site 缺省时兼容：默认使用第一个支持 TAGS 的站点
    const site = urlObj.searchParams.get('site') || (SITES.find((x) => x.caps.includes('TAGS'))?.id || '');
    let pool = [...new Set([...(TAG_POOL[site] || []), ...TAG_POOL.common, ...HOT_TAGS])];
    if (q) pool = pool.filter((t) => t.toLowerCase().includes(q));
    pool = pool.slice(0, 60).map((name) => ({ name, count: TAG_COUNTS[name] ?? int(mulberry32(hashStr(name)), 20, 9000) }));
    pool.sort((a, b) => b.count - a.count);
    json(res, 200, { tags: pool });
  },

  async following(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const page = Number(urlObj.searchParams.get('page') || 1);
    const limit = clamp(Number(urlObj.searchParams.get('limit') || 30), 1, 60);
    let sites = getEnabledSites().filter((s) => s.caps.includes('FOLLOWING'));
    const siteParam = urlObj.searchParams.get('site');
    if (siteParam && siteParam !== 'all') sites = sites.filter((s) => s.id === siteParam);
    const sections = sites.map((site) => {
      const st = STATE.authStatus[site.id];
      if (!st?.loggedIn) return { site: site.id, items: [], page, hasMore: false, error: `需要登录 ${site.name} 才能查看关注流` };
      const list = [...(ITEMS[site.id] || [])].sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0)).slice(6);
      return { site: site.id, ...paginate(list, page, limit) };
    });
    json(res, 200, { sections });
  },

  async authStatus(res) {
    const out = {};
    for (const s of SITES) {
      const st = STATE.authStatus[s.id] || { loggedIn: false };
      out[s.id] = { loggedIn: !!st.loggedIn, displayName: st.displayName, mode: st.mode };
    }
    json(res, 200, { sites: out });
  },

  async login(req, res, body) {
    const site = body.site;
    if (!SITE_MAP[site]) return err(res, 400, 'bad_request', '未知站点');
    if (!body.username || !body.password) return err(res, 400, 'bad_request', '用户名和密码不能为空');
    await sleep(650);
    if (String(body.password).length < 4) return err(res, 401, 'auth_failed', '账号或密码错误（mock：密码至少 4 位）');
    STATE.authStatus[site] = { loggedIn: true, displayName: body.username, mode: 'password' };
    STATE.config.auth[site] = { ...(STATE.config.auth[site] || {}), username: body.username, displayName: body.username };
    saveState();
    json(res, 200, { ok: true, message: `${SITE_MAP[site].name} 登录成功（mock）`, auth: { loggedIn: true, displayName: body.username } });
  },

  async cookie(req, res, body) {
    const site = body.site;
    if (!SITE_MAP[site]) return err(res, 400, 'bad_request', '未知站点');
    await sleep(500);
    if (!body.cookie || String(body.cookie).length < 8) return err(res, 400, 'auth_failed', 'Cookie 格式不正确（mock：至少 8 个字符）');
    STATE.authStatus[site] = { loggedIn: true, displayName: 'Cookie 用户', mode: 'cookie' };
    STATE.config.auth[site] = { ...(STATE.config.auth[site] || {}), cookie: body.cookie, extra: body.extra, displayName: 'Cookie 用户' };
    saveState();
    json(res, 200, { ok: true, message: `${SITE_MAP[site].name} Cookie 已保存（mock）` });
  },

  async logout(req, res, body) {
    const site = body.site;
    if (!SITE_MAP[site]) return err(res, 400, 'bad_request', '未知站点');
    STATE.authStatus[site] = { loggedIn: false };
    if (STATE.config.auth[site]) delete STATE.config.auth[site].cookie;
    saveState();
    json(res, 200, { ok: true });
  },

  async favorites(req, res, urlObj, body) {
    if (req.method === 'POST') {
      if (!body?.item) return err(res, 400, 'bad_request', '缺少 item');
      const { site, id } = body.item;
      STATE.favorites = STATE.favorites.filter((f) => !(f.site === site && f.id === id));
      STATE.favorites.unshift(body.item);
      saveState();
      return json(res, 200, { ok: true, items: STATE.favorites });
    }
    if (req.method === 'DELETE') {
      const site = urlObj.searchParams.get('site');
      const id = urlObj.searchParams.get('id');
      if (!site || !id) return err(res, 400, 'bad_request', '缺少 site/id');
      STATE.favorites = STATE.favorites.filter((f) => !(f.site === site && f.id === id));
      saveState();
      return json(res, 200, { ok: true, items: STATE.favorites });
    }
    json(res, 200, { items: STATE.favorites });
  },

  async history(req, res, urlObj, body) {
    if (req.method === 'POST') {
      if (!body?.item) return err(res, 400, 'bad_request', '缺少 item');
      const { site, id } = body.item;
      STATE.history = STATE.history.filter((h) => !(h.item.site === site && h.item.id === id));
      STATE.history.unshift({ item: body.item, viewedAt: now() });
      STATE.history = STATE.history.slice(0, 300);
      saveState();
      return json(res, 200, { ok: true });
    }
    json(res, 200, { items: STATE.history.map((h) => h.item) });
  },

  async providers(res) {
    const providers = (STATE.config.aiProviders || []).map((p) => ({ id: p.id, name: p.name, style: p.style, model: p.model, baseUrl: p.baseUrl, configured: !!p.apiKey }));
    json(res, 200, { providers });
  },

  async translate(req, res, body) {
    const texts = Array.isArray(body.texts) ? body.texts : [];
    if (!texts.length) return err(res, 400, 'bad_request', 'texts 不能为空');
    const providers = STATE.config.aiProviders || [];
    const provider = providers.find((p) => p.id === (body.providerId || STATE.config.activeProviderId)) || providers[0];
    if (!provider) return err(res, 400, 'no_provider', '尚未配置 AI 厂商');
    if (!provider.apiKey) return err(res, 400, 'provider_not_configured', `${provider.name} 尚未配置 API Key（mock）`);
    await sleep(160 + Math.min(700, texts.length * 55));
    const t0 = now();
    const translations = texts.map((t) => TR.get(t) || fakeTranslate(String(t)));
    json(res, 200, { translations, provider: provider.id, ms: now() - t0 });
  },

  async translateTest(req, res, body) {
    const providers = STATE.config.aiProviders || [];
    const provider = providers.find((p) => p.id === body.providerId);
    if (!provider) return err(res, 404, 'not_found', '厂商不存在');
    await sleep(900);
    if (!provider.apiKey) return json(res, 200, { ok: false, message: `${provider.name} 尚未配置 API Key` });
    json(res, 200, { ok: true, message: `${provider.name} 连接正常`, sample: '连接成功 · 译文示例：夜色温柔，灯火可亲。' });
  },

  async random(req, res, urlObj) {
    const fail = simulateFailure(urlObj);
    if (fail) return err(res, fail.code, fail.error, fail.message);
    const siteParam = urlObj.searchParams.get('site');
    const pool = siteParam && siteParam !== 'all'
      ? (ITEMS[siteParam] || [])
      : getEnabledSites().flatMap((s) => ITEMS[s.id] || []);
    if (!pool.length) return err(res, 404, 'not_found', '没有可用的作品');
    const item = pool[Math.floor(Math.random() * pool.length)];
    json(res, 200, { item });
  },

  async debugLogs(req, res) {
    json(res, 200, { lines: LOG_RING.slice(-80) });
  },

  async action(req, res, urlObj, body) {
    const siteId = req.method === 'POST' ? body.site : urlObj.searchParams.get('site');
    const id = req.method === 'POST' ? body.id : urlObj.searchParams.get('id');
    if (!SITE_MAP[siteId]) return err(res, 400, 'bad_request', '未知站点');
    const item = findItem(siteId, id);
    const supported = ['e621', 'furaffinity', 'rule34'].includes(siteId);
    if (!supported) return json(res, 200, { state: null });
    const needAuth = siteId === 'rule34' && !STATE.authStatus?.rule34?.loggedIn;
    const key = `${siteId}:${id}`;
    STATE.actions = STATE.actions || {};
    const cur = STATE.actions[key] || { faved: false, vote: 0, following: false };
    if (req.method === 'POST') {
      if (needAuth) return json(res, 200, { ok: false, state: null, message: 'Rule 34 需要先登录（user_id + API Key）才能收藏 / 投票' });
      const a = body.action;
      if (a === 'fav_add') cur.faved = true;
      else if (a === 'fav_remove') cur.faved = false;
      else if (a === 'vote_up') cur.vote = 1;
      else if (a === 'vote_down') cur.vote = -1;
      else if (a === 'unvote') cur.vote = 0;
      else if (a === 'follow') cur.following = true;
      else if (a === 'unfollow') cur.following = false;
      else return json(res, 200, { ok: false, state: null, message: '不支持的操作' });
      STATE.actions[key] = cur;
      if (item) {
        if (a === 'fav_add') item.favCount = (item.favCount || 0) + 1;
        if (a === 'fav_remove') item.favCount = Math.max(0, (item.favCount || 0) - 1);
        if (a === 'vote_up') item.score = (item.score || 0) + 1;
        if (a === 'vote_down') item.score = (item.score || 0) - 1;
        if (a === 'unvote') { /* 不再回滚，演示用 */ }
      }
      saveState();
      return json(res, 200, { ok: true, state: actionState(siteId, id, item, cur), message: '操作成功' });
    }
    json(res, 200, { state: actionState(siteId, id, item, cur) });
  },

  async reset(req, res) {
    STATE = defaultState();
    saveState();
    json(res, 200, { ok: true, message: 'mock 状态已重置' });
  },
};

/* ═════════════════════════════ 路由 ═════════════════════════════ */
const server = http.createServer(async (req, res) => {
  const urlObj = new URL(req.url, `http://${req.headers.host || '127.0.0.1'}`);
  const pathname = decodeURIComponent(urlObj.pathname);
  const t0 = now();

  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST,PUT,DELETE,OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type,Authorization',
    });
    return res.end();
  }

  if (pathname === '/img') return handleImg(req, res, urlObj);

  if (pathname.startsWith('/api/')) {
    const route = pathname.slice(5).replace(/\/+$/, '');
    try {
      let body = {};
      if (req.method === 'POST' || req.method === 'PUT' || req.method === 'DELETE') {
        try { body = await readBody(req); } catch (e) { return err(res, 400, 'bad_request', e.message); }
      }
      if (DELAY > 0) await sleep(DELAY * (0.6 + Math.random() * 0.8));
      const ts = `[${new Date().toTimeString().slice(0, 8)}] ${req.method} ${pathname}${urlObj.search ? urlObj.search.slice(0, 90) : ''} → `;
      const handlers = {
        'ping': () => API.ping(res),
        'sites': () => API.sites(res),
        'config': () => API.config(req, res, urlObj, body),
        'feed': () => API.feed(req, res, urlObj),
        'search': () => API.search(req, res, urlObj),
        'post': () => API.post(req, res, urlObj),
        'artist': () => API.artist(req, res, urlObj),
        'novels': () => API.novels(req, res, urlObj),
        'novel': () => API.novel(req, res, urlObj),
        'tags': () => API.tags(req, res, urlObj),
        'following': () => API.following(req, res, urlObj),
        'auth/status': () => API.authStatus(res),
        'auth/login': () => API.login(req, res, body),
        'auth/cookie': () => API.cookie(req, res, body),
        'auth/logout': () => API.logout(req, res, body),
        'favorites': () => API.favorites(req, res, urlObj, body),
        'history': () => API.history(req, res, urlObj, body),
        'translate/providers': () => API.providers(res),
        'translate': () => API.translate(req, res, body),
        'translate/test': () => API.translateTest(req, res, body),
        'random': () => API.random(req, res, urlObj),
        'action': () => API.action(req, res, urlObj, body),
        'debug/logs': () => API.debugLogs(req, res),
        '_reset': () => API.reset(req, res),
      };
      const h = handlers[route];
      if (!h) return err(res, 404, 'not_found', `接口不存在: ${pathname}`);
      await h();
      const line = `${new Date().toTimeString().slice(0, 8)} ${req.method} ${pathname}${urlObj.search ? urlObj.search.slice(0, 80) : ''} ${res.statusCode} ${now() - t0}ms`;
      LOG_RING.push(line);
      if (LOG_RING.length > 120) LOG_RING.shift();
      if (process.env.MOCK_LOG !== '0') console.log(ts + 'ok ' + (now() - t0) + 'ms');
    } catch (e) {
      console.error('[mock] 500', pathname, e);
      if (!res.headersSent) err(res, 500, 'internal', 'mock server 内部错误: ' + e.message);
    }
    return;
  }

  serveStatic(req, res, pathname);
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`\n  ╭─────────────────────────────────────────────╮`);
  console.log(`  │  FurHub mock server                          │`);
  console.log(`  │  http://127.0.0.1:${String(PORT).padEnd(5)}  (0.0.0.0)        │`);
  console.log(`  │  static: app/src/main/assets/web             │`);
  console.log(`  │  ${SITES.length} sites · ${Object.values(ITEMS).flat().length} items · ${NOVELS.length} novels${' '.repeat(5)}│`);
  console.log(`  ╰─────────────────────────────────────────────╯\n`);
});
