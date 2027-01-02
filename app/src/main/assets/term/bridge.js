/* This file is embedded verbatim in a CSP-restricted, offline document. */
(() => {
  'use strict';
  const term = new Terminal({
    fontFamily:'monospace', fontSize:14, lineHeight:1.13,
    cursorBlink:true, cursorStyle:'block', scrollback:4000,
    allowProposedApi:false, allowTransparency:false,
    scrollOnUserInput:true, drawBoldTextInBrightColors:true,
    linkHandler:{activate(){},allowNonHttpProtocols:false}
  });
  const host = document.getElementById('term');
  let attached=false;
  host.style.visibility='hidden';
  const reveal=()=>{
    if(host.style.visibility==='hidden'){
      host.style.visibility='visible';
      if(attached)term.focus();
    }
  };
  setTimeout(reveal,250);
  term.open(host);
  // No clipboard, title, window actions, bells, or navigation from server output.
  [0,1,2,8,52].forEach(id=>term.parser.registerOscHandler(id,()=>true));
  let port, silent=false;
  const post=(kind, data='')=>{if(port)port.postMessage(JSON.stringify({kind,data}));};
  function fit() {
    const screen = term.element.querySelector('.xterm-screen');
    if(!screen || !screen.clientWidth || !screen.clientHeight || host.clientWidth < 16 || host.clientHeight < 16)return;
    const w=screen.getBoundingClientRect().width / term.cols;
    const h=screen.getBoundingClientRect().height / term.rows;
    if(!w||!h)return;
    const cols=Math.min(512,Math.max(2,Math.floor((host.clientWidth-4)/w)));
    const rows=Math.min(256,Math.max(1,Math.floor((host.clientHeight-2)/h)));
    if(cols!==term.cols || rows!==term.rows){
      term.resize(cols,rows);
      term.scrollToBottom();
      // xterm can restore the old viewport while laying out the resized rows.
      requestAnimationFrame(()=>term.scrollToBottom());
    }
    post('size',[term.cols,term.rows]);
  }
  term.onData(text=>{ if(!silent)post('send',text); });
  term.onBinary(data=>{ if(!silent)post('binary',btoa(data)); });
  function snapshot(){
    const b=term.buffer.active;
    let all='';
    for(let i=Math.max(0,b.length-2000);i<b.length;i++){
      const line=b.getLine(i);
      if(!line) continue;
      if(!line.isWrapped&&all) all+='\n';
      all+=line.translateToString(true);
    }
    post('text',all.trimEnd().slice(-120000));
  }
  window.addEventListener('message', ev=>{
    if(attached || ev.data!=='attach'||ev.ports.length!==1)return;
    attached=true;port=ev.ports[0];
    port.onmessage=e=>{
      const m=JSON.parse(e.data);
      switch(m.kind){
        case 'bytes':
          silent=!!m.replay;
          if(m.gap){term.reset();term.writeln('[较早的输出已省略]');}
          term.write(Uint8Array.from(atob(m.data),c=>c.charCodeAt(0)),()=>{silent=false;post('ack');});
          break;
        case 'font':
          term.options.fontSize=m.data;
          requestAnimationFrame(fit);
          break;
        case 'theme':
          if(typeof m.data==='string'){
            document.documentElement.style.background=m.data;
            document.body.style.background=m.data;
            host.style.background=m.data;
            term.options.theme={...term.options.theme,background:m.data};
          }else if(m.data && typeof m.data==='object'){
            document.documentElement.style.background=m.data.background;
            document.body.style.background=m.data.background;
            host.style.background=m.data.background;
            term.options.theme=m.data;
          }
          reveal();
          requestAnimationFrame(fit);
          break;
        case 'scroll':term.scrollLines(m.data);break;
        case 'bottom':term.scrollToBottom();break;
        case 'key':{
          term.focus();
          let text=m.data;
          if(term.modes.applicationCursorKeysMode && /^\x1b\[[ABCDHF]$/.test(text))text='\x1bO'+text.slice(2);
          post('send',text);
          term.scrollToBottom();
          break;
        }
        case 'paste':term.paste(m.data);term.scrollToBottom();break;
        case 'snapshot':snapshot();break;
      }
    };
    fit();post('ready');term.focus();
  });
  new ResizeObserver(()=>requestAnimationFrame(fit)).observe(host);
})();
