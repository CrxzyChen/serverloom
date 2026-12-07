export function seriesPaths(points, from, to, max, step) {
  const paths=[];let current=[],previous
  for(const p of points||[]){
    if(p.value===null||!Number.isFinite(p.value)||p.invalid>0){if(current.length)paths.push(current.join(' '));current=[];previous=undefined;continue}
    if(previous!==undefined&&p.time-previous>step*1.5){if(current.length)paths.push(current.join(' '));current=[]}
    current.push(`${Math.max(0,Math.min(600,(p.time-from)/(to-from)*600))},${170-Math.max(0,p.value)/max*150}`);previous=p.time
  }
  if(current.length)paths.push(current.join(' '));return paths
}
export function bytes(value,rate=false){if(!Number.isFinite(value))return '—';const units=['B','KiB','MiB','GiB','TiB'];let i=0;while(value>=1024&&i<4){value/=1024;i++}return `${value.toFixed(i?2:0)} ${units[i]}${rate?'/s':''}`}
