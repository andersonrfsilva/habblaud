#!/usr/bin/env python3
"""Exercita foco e atalhos reais por XTest, com fixture isolada e sem automação interna."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

spec = importlib.util.spec_from_file_location('comparison', Path(__file__).with_name('compare-compose.py'))
comparison = importlib.util.module_from_spec(spec)
spec.loader.exec_module(comparison)
smoke = comparison.smoke


def command(fixture, text):
    fixture.process.stdin.write(text + '\n')
    fixture.process.stdin.flush()
    result = json.loads(fixture.process.stdout.readline())
    assert 'error' not in result, result
    return result


def type_text(desktop, text):
    for char in text:
        desktop.key({' ': 'space', '-': 'minus', '.': 'period', '/': 'slash'}.get(char, char.lower()), ('Shift_L',) if char.isupper() else ())

def composer_pointer(desktop, x, y=728, button=1, hold=0, leave=False, during_hold=None):
    def move(px, py):
        desktop.x.XWarpPointer(desktop.d, 0, desktop.mapped()[0], 0, 0, 0, 0, px, py)

    move(x, y)
    desktop.xt.XTestFakeButtonEvent(desktop.d, button, 1, 0)
    desktop.x.XSync(desktop.d, 0)
    if during_hold:
        during_hold()
    if leave:
        move(x, y - 90)
        desktop.x.XSync(desktop.d, 0)
    if hold:
        time.sleep(hold)
    if leave:
        move(x, y)
    desktop.xt.XTestFakeButtonEvent(desktop.d, button, 0, 0)
    desktop.x.XSync(desktop.d, 0)


def scroll_roles(desktop):
    desktop.x.XWarpPointer(desktop.d, 0, desktop.mapped()[0], 0, 0, 0, 0, 700, 600)
    for _ in range(4):
        for pressed in (1, 0):
            desktop.xt.XTestFakeButtonEvent(desktop.d, 5, pressed, 0)
    desktop.x.XSync(desktop.d, 0)
    time.sleep(.3)
    desktop.x.XWarpPointer(desktop.d, 0, desktop.mapped()[0], 0, 0, 0, 0, 1095, 430)
    desktop.xt.XTestFakeButtonEvent(desktop.d, 1, 1, 0)
    desktop.x.XWarpPointer(desktop.d, 0, desktop.mapped()[0], 0, 0, 0, 0, 1095, 464)
    desktop.xt.XTestFakeButtonEvent(desktop.d, 1, 0, 0)
    desktop.x.XSync(desktop.d, 0)
    time.sleep(.3)


class Session:
    def __init__(self, binary, display, port, theme, app_only_picker=False):
        self.desktop = comparison.Desktop(display)
        assert not self.desktop.mapped(), 'Display ocupado por outro Zaplaud'
        self.fixture = smoke.Fixture(port, allow='terminal,messages,permissions,spawn')
        self.directory = tempfile.TemporaryDirectory(prefix='zaplaud-keyboard-')
        self.data = Path(self.directory.name)
        (self.data / 'runtime').mkdir(mode=0o700)
        env = dict(os.environ, DISPLAY=display, ZAPLAUD_KEYRING='memory',
                   ZAPLAUD_THEME=theme, ZAPLAUD_DATA_DIR=str(self.data / 'state'),
                   XDG_RUNTIME_DIR=str(self.data / 'runtime'))
        if app_only_picker:
            # Exercise the in-app picker on runners with or without desktop picker helpers.
            env['PATH'] = str(self.data)
        self.log = open(f'/tmp/zaplaud-rs-keyboard-{theme}.log', 'w')
        self.app = subprocess.Popen([str(Path(binary).resolve())], env=env, stdout=self.log, stderr=self.log)
        smoke.wait_for(self.desktop.mapped, 'Janela não abriu', 30)
        self.desktop.resize(1100)
        self.desktop.x.XMoveWindow(self.desktop.d, self.desktop.mapped()[0], 0, 0)
        self.desktop.x.XSetInputFocus(self.desktop.d, self.desktop.mapped()[0], 1, 0)
        self.theme = theme
        self.port = port

    def login(self, tabs=False):
        d = self.desktop
        d.fill(167, f'http://127.0.0.1:{self.port}')
        if tabs:
            d.key('Tab')
            type_text(d, 'android-test')
            d.key('Tab')
            type_text(d, 'android-test')
            d.key('Tab')
            d.key('Return')
        else:
            d.fill(243, 'android-test')
            d.fill(319, 'android-test')
            d.click(550, 383)
        time.sleep(.5)
        dialog_color = d.image().getpixel((310, 340))
        d.click(760, 432)
        smoke.wait_for(lambda: (d.image().getpixel((310, 340)) != dialog_color
                               and d.image().getpixel((405, 327)) == dialog_color), 'Aviso de notificações não abriu')
        d.click(575, 402)
        smoke.wait_for(lambda: d.image().getpixel((360, 700)) == smoke.palette(self.theme)['outlineVariant'], 'Login/ordem Tab falhou', 30)
        time.sleep(1)

    def open_omp(self, row=245):
        smoke.wait_for(
            lambda: self.desktop.image().crop((12, row - 20, 60, row + 20)).getcolors(30) is None,
            'Avatar da conversa OMP não apareceu',
        )
        self.desktop.click(150, row)

    def open_conversation_menu(self):
        self.desktop.click(1072, 32)
        color = smoke.palette(self.theme)['surfaceContainer']
        smoke.wait_for(lambda: self.desktop.image().getpixel((1088, 75)) == color, 'Menu da conversa não abriu')

    def close(self):
        self.app.terminate()
        self.app.wait(timeout=10)
        self.fixture.stop()
        self.log.close()
        self.directory.cleanup()


def composer_gestures(session):
    d = session.desktop
    clip, send = 395, 1063
    colors = smoke.palette(session.theme)

    def stats():
        return command(session.fixture, 'stats')

    def count(key, expected):
        return len(stats()[key]) == expected

    def overlay():
        return d.image().getpixel((2, 2)) != colors['surface']

    def stop_marker():
        return any(rgb == colors['error'] for _, rgb in d.image().crop((1073, 727, 1085, 740)).getcolors(156))

    def capture(name):
        d.image().save(f'/tmp/zaplaud-rs-gestures-{name}-{session.theme}.png')

    session.open_omp()
    smoke.wait_for(lambda: d.image().getpixel((700, 640)) == colors['surface'], 'Transcrição OMP não apareceu')
    capture('composer')
    for button, hold in [(3, 0), (1, 1.2)]:
        composer_pointer(d, clip, button=button, hold=hold)
        smoke.wait_for(overlay, 'Shake não abriu confirmação')
        capture(f'shake-{button}')
        d.key('Escape')
        smoke.wait_for(lambda: not overlay(), 'Esc não dispensou shake')
    composer_pointer(d, clip)
    smoke.wait_for(overlay, 'Toque curto no clipe não abriu anexos')
    capture('attachment')
    d.key('Escape')
    smoke.wait_for(lambda: not overlay(), 'Esc não dispensou anexos')
    composer_pointer(d, send, hold=1.2, leave=True)
    assert count('controlRequests', 0) and count('messageRequests', 0), 'Arrastar e soltar executou ação'
    composer_pointer(d, send, hold=1.2)
    smoke.wait_for(lambda: count('controlRequests', 1), 'Pressão longa sem rascunho não parou')
    assert stats()['controlRequests'][-1]['stop'] is True
    d.click(650, 728)
    type_text(d, 'teste gesto')
    composer_pointer(d, send, leave=True, hold=.2)
    assert count('messageRequests', 0), 'Arrastar para fora e soltar dentro enviou mensagem'
    composer_pointer(d, send, hold=1.2)
    assert count('controlRequests', 1) and count('messageRequests', 0), 'Longo com parada pendente virou envio'
    composer_pointer(d, send)
    smoke.wait_for(lambda: count('messageRequests', 1), 'Toque curto não enviou')
    assert stats()['messageRequests'][-1]['text'] == 'teste gesto'
    command(session.fixture, 'deliver fixture:omp')
    smoke.wait_for(stop_marker, 'Parada não voltou após confirmação')
    composer_pointer(d, send, button=3)
    smoke.wait_for(lambda: count('controlRequests', 2), 'Clique direito não parou')
    assert stats()['controlRequests'][-1]['stop'] is True and count('messageRequests', 1)
    d.click(650, 728)
    type_text(d, 'linha')
    d.key('Return', ('Shift_L',))
    type_text(d, 'dois')
    assert count('messageRequests', 1), 'Shift+Enter enviou mensagem'
    d.key('Return')
    smoke.wait_for(lambda: count('messageRequests', 2), 'Enter não enviou mensagem')
    assert stats()['messageRequests'][-1]['text'] == 'linha\ndois'
    command(session.fixture, 'deliver fixture:omp')
    smoke.wait_for(stop_marker, 'Parada indisponível antes da troca')
    composer_pointer(d, send, hold=1.2, during_hold=lambda: command(session.fixture, 'clear fixture:omp'))
    smoke.wait_for(lambda: not stop_marker(), 'Troca de sessão não fechou o compositor antigo')
    assert count('controlRequests', 2) and count('messageRequests', 2), 'Trocar de sessão durante o gesto executou ação'
    capture('switch')
    print(json.dumps({'passed': ['shake-right', 'shake-hold', 'attach', 'cancelled-hold',
                                'stop-empty', 'long-not-send', 'send', 'stop-right', 'enter-send',
                                'session-switch'], 'theme': session.theme}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', required=True)
    parser.add_argument('--display', default='localhost:89')
    parser.add_argument('--port', type=int, default=14789)
    parser.add_argument('--theme', choices=['light', 'dark'], default='light')
    parser.add_argument('--composer-gestures', action='store_true')
    args = parser.parse_args()
    session = Session(args.binary, args.display, args.port, args.theme, app_only_picker=True)
    d = session.desktop
    passed = []
    try:
        session.login(tabs=not args.composer_gestures)
        if args.composer_gestures:
            composer_gestures(session)
            return
        passed.append('login-tab-order')
        closed = d.image().crop((400, 100, 1050, 650))

        def assert_closed(label):
            smoke.wait_for(lambda: comparison.ImageChops.difference(closed, d.image().crop((400, 100, 1050, 650))).getbbox() is None, label)

        def open_conversation(row=245):
            session.open_omp(row)
            smoke.wait_for(
                lambda: comparison.ImageChops.difference(closed, d.image().crop((400, 100, 1050, 650))).getbbox(),
                'Conversa não abriu',
            )

        open_conversation()
        transcript_box = (380, 400, 970, 660)
        colors = smoke.palette(args.theme)
        smoke.wait_for(lambda: d.image().getpixel((700, 640)) == colors['surface'], 'Transcrição OMP não apareceu')
        end = d.image().crop(transcript_box)
        d.key('Home')
        smoke.wait_for(
            lambda: comparison.ImageChops.difference(end, d.image().crop(transcript_box)).getbbox(),
            'Home não rolou a conversa',
        )
        d.key('End')
        smoke.wait_for(
            lambda: comparison.ImageChops.difference(end, d.image().crop(transcript_box)).getbbox() is None,
            'End não voltou ao fim da conversa',
        )
        d.key('Escape')
        assert_closed('Esc não fechou a conversa após rolar')
        passed.append('conversation-scroll-keys')

        for name, opener in [
            ('session-info', lambda: d.click(650, 32)),
            ('conversation-menu', session.open_conversation_menu),
            ('aside', lambda: (session.open_conversation_menu(), d.click(990, 328))),
            ('cast-dismiss', lambda: (session.open_conversation_menu(), d.click(1010, 472))),
            ('shake-confirm', lambda: composer_pointer(d, 395, button=3)),
            ('shake-hold-confirm', lambda: composer_pointer(d, 395, hold=1.2)),
            ('settings', lambda: (d.click(328, 36), d.click(375, 88))),
            ('settings-role-dialog', lambda: (d.click(328, 36), d.click(375, 88), scroll_roles(d), d.click(170, 291))),
            ('attachment-picker', lambda: d.click(395, 730)),
            ('permission', lambda: (command(session.fixture, 'permission fixture:omp bash'), time.sleep(.5), d.click(1024, 32))),
        ]:
            open_conversation()
            previous = d.image().crop((700, 100, 1050, 400))
            opener()
            time.sleep(.5)
            delta = comparison.ImageChops.difference(previous, d.image().crop((700, 100, 1050, 400)))
            assert sum(pixel != (0, 0, 0) for pixel in delta.getdata()) > 200, f'{name}: overlay não abriu'
            d.image().save(f'/tmp/zaplaud-rs-keyboard-{name}-{args.theme}.png')
            if name == 'settings-role-dialog':
                d.key('Escape')
                time.sleep(.2)
            d.key('Escape')
            time.sleep(.25)
            d.key('Escape')
            assert_closed(f'{name}: Esc não recuperou foco do shell')
            passed.append(name)
        d.click(316, 716)
        smoke.wait_for(lambda: command(session.fixture, 'stats')['castRequests'], 'Chamada direta não chegou')
        assert_closed('Chamada direta abriu diálogo')
        d.key('Down')
        d.key('Return')
        time.sleep(.7)
        assert comparison.ImageChops.difference(closed, d.image().crop((400, 100, 1050, 650))).getbbox(), 'Chamada direta: lista perdeu foco'
        d.key('Escape')
        assert_closed('Chamada direta: shell perdeu Esc')
        passed.append('cast-direct')
        d.click(328, 32)
        d.key('Escape')
        passed.append('list-menu')
        d.key('f', ('Control_L',))
        # A busca usa o fundo do campo, não o fundo da lista.
        smoke.wait_for(lambda: d.image().getpixel((300, 196)) == colors['surfaceContainerHigh'], 'Ctrl+F não abriu busca')
        d.key('Escape')
        d.key('Down')
        d.key('Down')
        d.key('Up')
        d.key('Return')
        time.sleep(.5)
        assert comparison.ImageChops.difference(closed, d.image().crop((400, 100, 1050, 650))).getbbox(), 'Up/Down/Enter não abriram conversa'
        passed.append('search-list-navigation')
        # O pedido de aprovação move a conversa OMP para o topo e abre a folha ao selecioná-la.
        open_conversation(218)
        def permission_open():
            return d.image().getpixel((2, 2)) != colors['surface']

        smoke.wait_for(permission_open, 'Aprovação não reabriu pelo botão da lista')
        d.key('Escape')
        smoke.wait_for(lambda: not permission_open(), 'Esc não fechou a aprovação aberta pela lista')
        passed.append('list-permission-escape')
        before = len(command(session.fixture, 'stats')['messageRequests'])
        d.click(650, 728)
        type_text(d, 'linha')
        d.key('Return', ('Shift_L',))
        type_text(d, 'dois')
        assert len(command(session.fixture, 'stats')['messageRequests']) == before, 'Shift+Enter enviou mensagem'
        d.key('Return')
        smoke.wait_for(lambda: len(command(session.fixture, 'stats')['messageRequests']) > before, 'Enter não enviou mensagem')
        request = command(session.fixture, 'stats')['messageRequests'][-1]
        assert request['text'] == 'linha\ndois', request
        passed.append('enter-send-shift-enter-newline')
        print(json.dumps({'passed': passed, 'theme': args.theme}))
    finally:
        session.close()


if __name__ == '__main__':
    main()
