// The PC app and the phone app are updated on different days, so every version has to get along with older ones.
//
//   node .github/versions.mjs check   Compares what the apps say to each other with the last release.
//   node .github/versions.mjs list    The releases that try-older-versions.sh has to try.
//   node .github/versions.mjs last    The last release, for try-update.sh.
//
// CONTRIBUTING.md explains what to do when this complains.
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'

const LABEL = 'drops-old-versions'
const PC = 'windows/src/Protocol.cs'
const PHONE = 'android/app/src/main/java/com/metergames/pastebounce/PcClient.kt'

const git = (...args) => execFileSync('git', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
const find = (text, pattern) => pattern.exec(text)?.[1]
const number = (text, pattern) => Number(find(text, pattern) ?? NaN)

/** What a version of the source speaks. null for a release from before the apps told each other. */
function read(open) {
  const pc = open(PC)
  const phone = open(PHONE)
  const requests = {}
  for (const [, name, value, since] of (find(phone, /enum class Request\([^)]*\) \{([^}]*)\}/) ?? '').matchAll(/(\w+)\((\d+), (\d+)\)/g)) {
    requests[name] = { number: Number(value), since: Number(since) }
  }
  const pcRequests = {}
  for (const [, name, value] of (find(pc, /enum Request : byte \{([^}]*)\}/) ?? '').matchAll(/(\w+) = (\d+)/g)) pcRequests[name.toUpperCase()] = Number(value)
  const spoken = {
    newest: number(phone, /const val NEWEST = (\d+)/), oldest: number(phone, /const val OLDEST = (\d+)/), requests,
    pcNewest: number(pc, /const byte Newest = (\d+)/), pcOldest: number(pc, /const byte Oldest = (\d+)/), pcRequests,
  }
  const complete = [spoken.newest, spoken.oldest, spoken.pcNewest, spoken.pcOldest].every(Number.isInteger) && Object.keys(requests).length > 0
  return complete ? spoken : null
}

const now = read(file => fs.readFileSync(file, 'utf8'))
if (!now) throw new Error(`Can't find the versions or the requests in ${PC} and ${PHONE}.`)

// A release is a tag on main. The commit that is being released right now doesn't count as an older one.
const tags = git('tag', '--list', 'v*', '--merged', 'HEAD', '--sort=-v:refname').split('\n').filter(Boolean)
const here = git('tag', '--points-at', 'HEAD').split('\n')
const releases = tags.filter(tag => !here.includes(tag))
  .map(tag => ({ tag, ...read(file => git('show', `${tag}:${file}`)) }))
  .filter(release => release.newest)

function check() {
  const wrong = []
  if (now.newest !== now.pcNewest || now.oldest !== now.pcOldest) {
    wrong.push([PC, `The PC app speaks versions ${now.pcOldest} to ${now.pcNewest}, but the phone app ${now.oldest} to ${now.newest}. They have to be the same.`])
  }
  for (const name of new Set([...Object.keys(now.requests), ...Object.keys(now.pcRequests)])) {
    if (now.requests[name]?.number !== now.pcRequests[name]) wrong.push([PC, `The two apps don't have the same number for the request ${name}.`])
    if (now.requests[name]?.since > now.newest) wrong.push([PHONE, `${name} came with version ${now.requests[name].since}, but the newest version is ${now.newest}. Raise it in both apps.`])
  }

  const last = releases[0]
  if (!last) {
    console.log('There is no older release to compare with yet.')
  } else {
    console.log(`${last.tag} speaks versions ${last.oldest} to ${last.newest}. This one speaks ${now.oldest} to ${now.newest}.`)
    if (now.newest < last.newest) wrong.push([PHONE, `${last.tag} already speaks version ${last.newest}, so the newest version can't be ${now.newest}.`])
    if (now.oldest < last.oldest) wrong.push([PHONE, `${last.tag} no longer speaks anything older than version ${last.oldest}, so the oldest version can't be ${now.oldest}.`])
    for (const [name, request] of Object.entries(last.requests)) {
      const same = now.requests[name]
      if (same?.number !== request.number || same?.since !== request.since) wrong.push([PHONE, `${last.tag} uses the request ${name}(${request.number}, ${request.since}). It has to stay exactly like that. Add a new request instead.`])
    }
    for (const [name, request] of Object.entries(now.requests)) {
      if (!last.requests[name] && request.since <= last.newest) wrong.push([PHONE, `${name} is new, but says that version ${request.since} already had it. ${last.tag} doesn't know it. Raise the newest version to ${last.newest + 1} in both apps and use that number.`])
    }
    if (now.oldest > last.oldest) {
      const left = releases.filter(release => release.newest < now.oldest).map(release => release.tag)
      const who = left.length ? `Everyone who still has ${left.join(', ')} on one of their devices can't transfer anything until they update it.` : 'No release stops working right now.'
      if ((process.env.LABELS ?? '').split(',').includes(LABEL)) console.log(`::warning::This drops old versions, and the label ${LABEL} allows it. ${who}`)
      else if (process.env.IS_PULL_REQUEST === 'true') wrong.push([PC, `This raises the oldest version that still works to ${now.oldest}. ${who} If that is really meant, the maintainer adds the label ${LABEL} and runs this check again.`])
      else console.log(`::warning::This drops old versions. ${who}`)
    }
  }

  for (const [file, text] of wrong) console.log(`::error file=${file}::${text}`)
  if (wrong.length) process.exit(1)
  console.log('What the apps say to each other fits.')
}

/** The newest release, and the oldest one that is still supported. What lies between speaks nothing else. */
function list() {
  const supported = releases.filter(release => release.newest >= now.oldest).map(release => release.tag)
  console.log([...new Set([supported[0], supported.at(-1)])].filter(Boolean).join('\n'))
}

const last = () => console.log(releases[0]?.tag ?? '')

;({ check, list, last })[process.argv[2]]()
