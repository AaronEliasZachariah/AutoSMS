// Launch the puppeteer-downloaded headless shell with rootless-extracted libs (see README: /workspace/tools/libs)
const fs=require('fs'),path=require('path'),os=require('os');
const puppeteer=require('/workspace/tools/web/node_modules/puppeteer');
function shell(){const base=path.join(os.homedir(),'.cache/puppeteer/chrome-headless-shell');
  const v=fs.readdirSync(base)[0];const d=path.join(base,v);const s=fs.readdirSync(d)[0];return path.join(d,s,'chrome-headless-shell')}
process.env.LD_LIBRARY_PATH='/workspace/tools/libs/x/usr/lib/aarch64-linux-gnu:'+(process.env.LD_LIBRARY_PATH||'');
module.exports=()=>puppeteer.launch({headless:'shell',executablePath:shell(),
  args:['--no-sandbox','--allow-file-access-from-files','--font-render-hinting=none','--force-color-profile=srgb','--disable-gpu','--hide-scrollbars']});
