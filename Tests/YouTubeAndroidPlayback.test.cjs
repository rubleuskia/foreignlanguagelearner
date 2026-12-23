// The Android player page (android/app/src/main/assets/youtube_player.html) under the same checks as
// YouTubePlayback.test.cjs runs on the iOS page: the bridge is the FllYouTube JavaScript interface instead of
// webkit.messageHandlers, and the placeholders are filled as YouTubePlayerView.playerPage fills them.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');

function playerPage() {
    const source = fs.readFileSync('android/app/src/main/assets/youtube_player.html', 'utf8');
    const match = source.match(/<body><div id="player"><\/div><script>([\s\S]*?)<\/script>/);
    assert.ok(match, 'The player page should contain its inline script');
    const script = match[1].replaceAll('__VIDEO_ID__', 'lmaZWix9h6M')
        .replaceAll('__START_INT__', '45').replaceAll('__START__', '45.750');
    const messages = [];
    let options, poll, seek, played = false;
    const player = {
        state: -1, time: 0, duration: 0,
        seekTo(time) { seek = time; },
        playVideo() { played = true; },
        getCurrentTime() { return this.time; },
        getPlayerState() { return this.state; },
        getDuration() { return this.duration; }
    };
    const context = vm.createContext({
        YT: { Player: function (_, value) { options = value; return player; } },
        FllYouTube: { post: value => messages.push(JSON.parse(value)) },
        JSON,
        setInterval: callback => { poll = callback; }
    });
    vm.runInContext(script, context);
    context.onYouTubeIframeAPIReady();
    return { player, messages, poll: () => poll(), options: () => options,
        ready() { options.events.onReady({ target: player }); }, seek: () => seek, played: () => played };
}

test('the page has no placeholders left besides the three the view fills', () => {
    const source = fs.readFileSync('android/app/src/main/assets/youtube_player.html', 'utf8');
    assert.deepEqual([...new Set(source.match(/__[A-Z_]+__/g))].sort(), ['__START_INT__', '__START__', '__VIDEO_ID__']);
});

test('autoplay resumes at the saved fractional position when the player becomes ready', () => {
    const page = playerPage();
    assert.equal(page.options().playerVars.autoplay, 1);
    assert.equal(page.options().playerVars.start, 45);
    page.ready();
    assert.equal(page.seek(), 45.75);
    assert.equal(page.played(), true);
});

test('unloaded and buffering states cannot overwrite the saved position with zero', () => {
    const page = playerPage();
    for (const state of [-1, 3, 5]) {
        page.player.state = state;
        page.player.duration = 100;
        page.poll();
        assert.equal(page.messages.at(-1).time, undefined);
    }
    page.player.state = 1;
    page.player.time = 46;
    page.poll();
    assert.equal(page.messages.at(-1).time, 46);
    assert.equal(page.messages.at(-1).playing, true);
    page.player.state = 2;
    page.player.time = 60;
    page.poll();
    assert.equal(page.messages.at(-1).time, 60);
    assert.equal(page.messages.at(-1).playing, false);
});

test('blocked autoplay and player errors are posted to the native reader', () => {
    const page = playerPage();
    page.options().events.onAutoplayBlocked();
    assert.equal(page.messages.at(-1).autoplayBlocked, true);
    page.options().events.onError({ data: 150 });
    assert.equal(page.messages.at(-1).error, 150);
});
