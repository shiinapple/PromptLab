import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { mkdtemp, readdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawn, spawnSync } from 'node:child_process'
import { once } from 'node:events'
import { runCommand, parseOutputs, SESSION_COMMAND, SETUP_COMMAND } from '../src/practice/manualCommand.ts'

for (const shell of ['bash','zsh']) {
  test(shell+' terminal: keep partial results, propagate failure, clean request', async ctx=>{
    if (spawnSync(shell,['--version']).error) return ctx.skip(shell+' unavailable')
    const dir=await mkdtemp(join(tmpdir(),'promptlab-test-'))
    const server=createServer((req,res)=>{
      let body=''
      req.setEncoding('utf8').on('data',chunk=>body+=chunk).on('end',()=>{
        const {messages}=JSON.parse(body)
        if(messages[0].content==='fail') res.writeHead(503).end()
        else res.end(JSON.stringify({choices:[{finish_reason:'stop',message:{content:'checked'}}]}))
      })
    })
    ctx.after(async()=>{server.close();await rm(dir,{recursive:true,force:true})})
    server.listen(0,'127.0.0.1')
    await once(server,'listening')
    const env={PATH:process.env.PATH, HOME:dir,TMPDIR:dir,PROMPTLAB_KEY:'fake-test-key',PROMPTLAB_MODEL:'example',
      PROMPTLAB_BASE_URL:'http://127.0.0.1:'+server.address().port+'/chat/completions'}
    for(const command of [SESSION_COMMAND,SETUP_COMMAND]){
      const check=spawnSync(shell,['-n','-c',command],{env})
      assert.equal(check.status,0,String(check.stderr))
    }
    const run=async values=>{
      const batch=values.map(content=>({runId:content,caseId:content,request:{messages:[{role:'user',content}]}}))
      const child=spawn(shell,['-c',runCommand(batch)],{env})
      let output='',error=''
      child.stdout.on('data',chunk=>output+=chunk)
      child.stderr.on('data',chunk=>error+=chunk)
      const [status]=await once(child,'close')
      assert.equal((output + error).includes(env.PROMPTLAB_KEY), false)
      assert.deepEqual(await readdir(dir),[])
      return {status,results:[...parseOutputs(output,values)]}
    }
    assert.deepEqual(await run(['ok','fail']),{status:1,results:[['ok','checked']]})
    assert.deepEqual(await run(['ok']),{status:0,results:[['ok','checked']]})
  })
}
