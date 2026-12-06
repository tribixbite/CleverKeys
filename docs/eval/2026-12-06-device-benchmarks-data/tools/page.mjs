// prints the benchmark page as a data: URL. The textarea logs every input/focus event with a
// wall-clock timestamp (performance.timeOrigin + performance.now(), ms) into window.L.
const html = `<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
<body style="margin:0;background:#111;color:#eee"><textarea id=t style="width:94vw;height:26vh;font-size:16px;margin:2vw"></textarea>
<div id=s>bench</div><script>
window.L=[];var t=document.getElementById('t');
function rec(k){L.push([performance.timeOrigin+performance.now(),k,t.value])}
t.addEventListener('input',function(){rec('i')});
t.addEventListener('focus',function(){rec('f')});
t.addEventListener('blur',function(){rec('b')});
</script>`;
console.log('data:text/html;charset=utf-8,' + encodeURIComponent(html));
