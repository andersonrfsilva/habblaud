#!/usr/bin/env python3
"""Verifica Dispensar pelo menu da linha na lista do Zaplaud real, sob Xvfb, com um agente aberto por Novo."""
import importlib.util
import os
from pathlib import Path
import sys
import time
from urllib.parse import urlparse

spec = importlib.util.spec_from_file_location('keyboard', Path(__file__).with_name('keyboard-smoke.py'))
keyboard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(keyboard)


def run(binary):
    session = keyboard.Session(binary, os.environ['DISPLAY'], 0, 'light')
    d = session.desktop
    wait = keyboard.smoke.wait_for
    shots = os.environ.get('DISMISS_SHOTS')

    def command(text):
        return keyboard.command(session.fixture, text)

    def dismisses():
        return sum(count for path, count in command('stats')['posts'].items()
                   if path.startswith('/api/agents/') and path.endswith('/dismiss'))

    def corner():
        return d.image().getpixel((2, 2))

    def shot(name):
        if shots:
            d.image().save(f'{shots}/{name}.png')

    def context_click(x, y):
        d.x.XWarpPointer(d.d, 0, d.mapped()[0], 0, 0, 0, 0, x, y)
        for pressed in (1, 0):
            d.xt.XTestFakeButtonEvent(d.d, 3, pressed, 0)
        d.x.XSync(d.d, 0)
        time.sleep(.35)

    try:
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

        # Sem elenco livre, Novo chama direto; o consumo abre o agente `novo-…` como o auxiliar faria.
        command('cast-empty')
        wait(lambda: d.image().getpixel((306, 730)) == palette['primaryContainer'],
             'Botão Chamar contato não apareceu')
        d.click(316, 716)
        wait(lambda: command('stats')['castRequests'], 'Novo não chegou ao servidor')
        consumed = command('cast-consume')['consumed']
        assert len(consumed) == 1 and consumed[0]['cast'].startswith('novo-'), consumed
        # O agente novo abre sozinho e fica no topo da lista de abertas.
        wait(lambda: d.image().getpixel((300, 125)) == palette['secondaryContainer'],
             'Agente Novo não abriu no topo da lista')
        # A lista só oferece Dispensar depois da consulta periódica de /api/cast/jobs (5 s).
        time.sleep(7)
        assert dismisses() == 0
        context_click(150, 148)
        shot('2-menu')
        # Com Dispensar, o menu da linha tem três itens e desce até y≈295.
        wait(lambda: d.image().getpixel((300, 285)) == palette['surfaceContainer'],
             'Menu da linha não oferece Dispensar')
        surface_dialog = d.image().getpixel((2, 2))
        d.click(200, 268)
        shot('3-confirmation')
        wait(lambda: corner() != surface_dialog, 'Confirmação de Dispensar não apareceu', 5)
        assert dismisses() == 0, 'Dispensar saiu sem confirmação'
        d.click(700, 432)
        wait(lambda: dismisses() == 1, 'POST /api/agents/…/dismiss não chegou ao servidor')
        time.sleep(2)
        assert dismisses() == 1, 'Dispensar repetiu o POST'
        print('Dispensar pela lista: confirmação abriu; um POST /api/agents/…/dismiss.')
    finally:
        session.close()


if __name__ == '__main__':
    run(sys.argv[1])
