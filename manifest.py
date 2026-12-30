import json,sys,re,datetime,os,pathlib
v,repo=sys.argv[1:];d=json.load(open('upstream.json'));assert d['tag_name']==v and not d['prerelease'] and not d['draft']
notes=(d.get('body') or '').strip() or '官方未提供本版更新说明。'
notes=re.sub(r'https?://[^\s)]+\.apk\b','（请使用下方修改版下载按钮）',notes,flags=re.I)
text=f'### 官方更新 · {v}\n\n{notes}\n\n### 修改版说明\n\n解除聊天页对未配置的 Firebase 统计服务的强制依赖。恢复原包名 me.rerere.rikkahub，签名与官方不同，无法覆盖官方版。勿在完整迁移工作区前卸载原版；ChatGPT 订阅过滤不兼容的明文思考，并可选择官方登录或旧版 Codex CLI 登录（旧版可显示用量）；应用内更新仅下载修改版。'
version=v+'.5';name=f'RikkaHub-Mod-{version}-arm64-v8a.apk';size=os.stat(name).st_size;assert size>0
meta=dict(version=version,publishedAt=datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'),changelog=text,downloads=[dict(name=name,size=f'{size/1048576:.1f} MB',url=f'https://github.com/{repo}/releases/download/v{version}/{name}')]);pathlib.Path('original.json').write_text(json.dumps(meta,ensure_ascii=False));pathlib.Path('notes.md').write_text(text)
