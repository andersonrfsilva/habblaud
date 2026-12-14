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


def run(binary, empty):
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
        d.click(180, 87)
        d.key('f', ('Control_L',))
        keyboard.type_text(d, 'Retomada Direta')
        wait(lambda: d.image().getpixel((30, 220)) != palette['background'],
             'Sessão encerrada não apareceu')
        d.click(145, 209)
        wait(lambda: d.image().getpixel((306, 730)) == palette['primaryContainer'],
             'Botão Chamar contato não apareceu')
        wait(lambda: d.image().crop((1015, 23, 1033, 41)).getcolors(2) is None,
             'Botão Retomar conversa não apareceu')
        if empty:
            command('cast-empty')
        d.click(1024, 32)
        wait(lambda: len(requests()) == 1, 'Retomada direta não chegou')
        resume = {'path': '/api/cast/new', 'status': 202, 'account': seeded['account'],
                  'room': seeded['project'], 'session': seeded['sessionId']}
        start = {'path': '/api/cast/new', 'status': 202}
        if not empty:
            resume.update(path='/api/cast/bia/start', mode='resume')
            # Bia ainda tem um pedido pendente: Caio é o próximo livre.
            start.update(path='/api/cast/caio/start', mode='new')
        assert requests() == [resume], requests()
        def notice_color():
            return d.image().getpixel((496, 96))

        wait(lambda: notice_color() == palette['primaryContainer'], 'Aviso flutuante não apareceu')
        assert corner() == surface, 'Aviso deslocou o cabeçalho ou deixou um diálogo aberto'
        d.click(316, 716)
        wait(lambda: len(requests()) == 2, 'Novo contato não foi chamado diretamente')
        assert requests() == [resume, start], requests()
        jobs = command('cast-consume')['consumed']
        assert any(job.get('resume') == seeded['sessionId'] for job in jobs), jobs
        assert corner() == surface, 'Abertura direta deixou um diálogo aberto'
        wait(lambda: notice_color() == palette['secondaryContainer'], 'Conclusão não apareceu', 12)
        wait(lambda: notice_color() != palette['secondaryContainer'], 'Conclusão não sumiu em 2,5 s', 2.5)
        print('Novo e Retomar: um POST por clique', 'sem elenco.' if empty else 'com elenco.')
    finally:
        session.close()


if __name__ == '__main__':
    run(sys.argv[1], empty=False)
    run(sys.argv[1], empty=True)
