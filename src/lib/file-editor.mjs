// Keep tokenisation local and bounded. Vue renders every fragment as plain text.
export function syntaxLine(line) {
  if (line.length > 4096) return [{text:line}]
  const tokens = [], pattern = /#[^\n]*|\/\/[^\n]*|;[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[\w.-]+|[^\w"'#;./-]+|./g
  for (const match of line.matchAll(pattern)) {
    const text = match[0]
    const after = line.slice(match.index+text.length)
    let type
    if (/^(?:#|\/\/|;)/.test(text)) type = 'comment'
    else if (/^[\w."'-]/.test(text) && /^\s*[:=]/.test(after)) type = 'key'
    else if (/^["']/.test(text)) type = 'string'
    else if (/^(?:true|false|null|yes|no|on|off|export|if|else|then|fi|return|function|server|location|listen)$/i.test(text)) type = 'keyword'
    else if (/^-?\d+(?:\.\d+)?(?:[kmg]b?|ms|s)?$/i.test(text)) type = 'number'
    tokens.push({text,type})
    if (tokens.length > 240) return [{text:line}]
  }
  return tokens
}

export function markedLine(line,query) {
  if (!query || !line.includes(query)) return syntaxLine(line)
  const output=[]
  let from=0, start=line.indexOf(query)
  while (start!==-1 && output.length<160) {
    if (start>from) output.push(...syntaxLine(line.slice(from,start)))
    output.push({text:query,type:'match'})
    from=start+query.length
    start=line.indexOf(query,from)
  }
  if (from<line.length) output.push(...syntaxLine(line.slice(from)))
  return output
}

export function replaceMatches(text,find,replacement) {
  if (!find) return {text,count:0}
  let count=0, pos=0
  while ((pos=text.indexOf(find,pos))!==-1) {
    count++
    pos+=find.length
  }
  // Check before constructing a potentially huge expanded string. A callback
  // keeps dollar expressions literal, including $&, $' and $1 in shell files.
  if (text.length+(replacement.length-find.length)*count>256*1024)
    throw new Error('替换结果超过 256 KiB，请缩小范围')
  const value=text.replaceAll(find,()=>replacement)
  if (new TextEncoder().encode(value).byteLength>256*1024)
    throw new Error('替换结果超过 256 KiB，请缩小范围')
  return {text:value,count}
}

// Heuristic preflight only. Never send automatically. A user can still edit
// the proposed content and review the final composer before submitting.
export function redactSecrets(text) {
  const hidden='[已隐藏]'
  return text
    .replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g,'')
    .replace(/-----BEGIN [A-Z0-9 ]{0,48}PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]{0,48}PRIVATE KEY-----|$)/g,hidden)
    .replace(/^[\s\S]*?-----END [A-Z0-9 ]{0,48}PRIVATE KEY-----/,hidden)
    .replace(/(\b(?:https?|postgres(?:ql)?|mysql|redis|mongodb(?:\+srv)?|amqp|sftp):\/\/)[^\s/@]+@/gi,'$1'+hidden+'@')
    .replace(/((?:^|[^\w])(?:bearer|basic)\s+)[^\s"',;]+/gi,'$1'+hidden)
    .replace(/((?:password|passwd|passphrase|pwd|secret|token|api[_-]?key|private[_-]?key|access[_-]?key(?:[_-]?id)?|authorization|cookie|口令|密码|密钥)["']?[ \t]*[:=][ \t]*)[^\r\n]*/gi,'$1'+hidden)
    .replace(/\b(?:sk-[a-zA-Z0-9_-]{12,}|gh[pousr]_[a-zA-Z0-9_]{16,}|github_pat_[a-zA-Z0-9_]{16,}|eyJ[\w-]+\.[\w-]+\.[\w-]+)\b/g,hidden)
}
