// Runs in the repair sandbox only. Formula input is Base64 JSON, never code.
globalThis.qbookCheckFormulas=function(encoded){
  const bytes=Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));
  const rows=JSON.parse(new TextDecoder().decode(bytes));
  if(typeof katex.renderToString!=='function')return null;
  const bad=[];
  for(let i=0;i<rows.length;i++){
    try {
      katex.renderToString(rows[i][0],{
        displayMode:rows[i][1],throwOnError:true,trust:false,strict:'ignore'
      });
    } catch(error) {
      // Engine failures must not trigger resubmission of valid equations.
      if(!(error instanceof katex.ParseError))return null;
      bad.push(i);
    }
  }
  return bad;
};
