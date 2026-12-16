/* Small native commands update the existing document; book text never rides along. */
window.QbookControls=(data,adapter)=>{
  let version=data.navigationVersion||0,appliedVersion=version,initialized=false,pending=null,sequence=0,pendingPlace=null;
  let currentStyle=JSON.stringify(data.style);
  const frame=()=>new Promise(resolve=>requestAnimationFrame(resolve));
  function complete(){adapter.ready(true);document.documentElement.dataset.ready='true';adapter.report();window.ReaderBridge?.loaded(version);}
  async function update(command){
    if(!initialized){pending=command;return;}
    const navigation=command.navigation,nextStyle=JSON.stringify(command.style);
    if(navigation.version<version)return;
    const move=navigation.version!==appliedVersion,restyle=nextStyle!==currentStyle;
    if(!move&&!restyle)return;
    const token=++sequence,place=move?navigation:(pendingPlace||adapter.capture());pendingPlace=place;
    adapter.ready(false);document.documentElement.dataset.ready='false';
    if(restyle){currentStyle=nextStyle;data.style=command.style;adapter.style(command.style);}
    if(move){version=navigation.version;data.navigationVersion=version;data.initialQuestion=navigation.id;data.fraction=navigation.fraction;data.anchor=navigation.anchor;await adapter.navigate(navigation);}
    await document.fonts.ready;await frame();await frame();
    if(token!==sequence)return;
    adapter.restore(place);appliedVersion=version;pendingPlace=null;complete();
  }
  window.qbookUpdate=update;
  return {version:()=>version,loaded(){initialized=true;complete();if(pending){const next=pending;pending=null;update(next);}}};
};
