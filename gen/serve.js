const http=require('http'),fs=require('fs'),path=require('path');
const root=path.resolve(__dirname,'..');
http.createServer((q,s)=>{let f=path.join(root,decodeURIComponent(q.url.split('?')[0]));if(!f.startsWith(root))return s.end();
fs.readFile(f,(e,d)=>{if(e){s.statusCode=404;return s.end('nf')}s.setHeader('Content-Type',f.endsWith('.html')?'text/html; charset=utf-8':f.endsWith('.svg')?'image/svg+xml':'application/javascript');s.end(d)})}).listen(8765);
