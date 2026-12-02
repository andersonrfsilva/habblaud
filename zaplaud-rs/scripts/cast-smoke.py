#!/usr/bin/env python3
"""Verifica Novo e Retomar pelo Zaplaud real, sob Xvfb, com e sem elenco."""
import importlib.util
import os
from pathlib import Path
import sys
from urllib.parse import urlparse

spec = importlib.util.spec_from_file_location('keyboard', Path(__file__).with_name('keyboard-smoke.py'))
keyboard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(keyboard)


def run(binary):
    session = keyboard.Session(binary, os.environ['DISPLAY'], 0, 'light')
    d = session.desktop
    wait = keyboard.smoke.wait_for

    def command(text):
        return keyboard.command(session.fixture, text)

    def requests():
        return command('stats')['castRequests']

    def corner():
        return d.image().getpixel((2, 2))

    try:
        seeded = command('seed-closed-omp 12345678-1234-1234-1234-123456789abc Retomada Direta')
        d.fill(167, f'http://127.0.0.1:{urlparse(session.fixture.ready["url"]).port}')
        d.fill(243, 'android-test')
        d.fill(319, 'android-test')
        login = corner()
        d.click(550, 383)
        wait(lambda: corner() != login, 'Confirmação HTTP não apareceu')
        d.click(760, 432)
        palette = keyboard.smoke.palette('light')
        surface = palette['surface']
        wait(lambda: d.image().getpixel((550, 320)) == palette['surfaceContainerHigh'],
             'Oferta de notificações não apareceu')
        d.click(574, 401)
        wait(lambda: corner() == surface, 'Lista não abriu')
        d.click(260, 87)
        d.key('f', ('Control_L',))
        keyboard.type_text(d, 'Retomada Direta')
        wait(lambda: d.image().getpixel((30, 260)) != palette['background'],
             'Sessão encerrada não apareceu')
        d.click(145, 249)
        wait(lambda: d.image().getpixel((306, 730)) == palette['primaryContainer'],
             'Botão Chamar contato não apareceu')
        wait(lambda: d.image().crop((1015, 23, 1033, 41)).getcolors(2) is None,
             'Botão Retomar conversa não apareceu')
        for x, y in [(316, 716), (1024, 32)]:
            d.click(x, y)
            wait(lambda: corner() != surface, f'Seletor não abriu com elenco livre em {(x, y)}')
            d.key('Escape')
            wait(lambda: corner() == surface, 'Seletor não fechou')
            assert not requests(), 'Um pedido saiu sem o usuário escolher'

        command('cast-empty')
        d.click(1024, 32)
        wait(lambda: len(requests()) == 1, 'Retomada direta não chegou')
        assert requests()[0] == {'path': '/api/cast/new', 'status': 202, 'account': seeded['account'],
                                 'room': seeded['project'], 'session': seeded['sessionId']}, requests()
        assert command('cast-consume')['consumed'][0]['resume'] == seeded['sessionId']

        d.click(316, 716)
        wait(lambda: len(requests()) == 2, 'Novo contato não foi chamado diretamente')
        assert requests()[1] == {'path': '/api/cast/new', 'status': 202}, requests()
        assert corner() == surface, 'Abertura direta deixou um diálogo aberto'
        print('Novo e Retomar: seletor com elenco; um POST por clique sem elenco.')
    finally:
        session.close()


if __name__ == '__main__':
    run(sys.argv[1])
