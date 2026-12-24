---
title: Rabbit R1 custom ROM
description: Can you put a custom ROM on the Rabbit R1? How r1os, a custom OS for the R1, installs, what it runs, and how to go back to stock.
group: start
order: 3
---

# Rabbit R1 custom ROM: questions and answers

r1os is an open-source custom OS for the Rabbit R1, and the most common questions about putting a custom ROM on an R1 are answered here. For the steps themselves, see [Install](/docs/start).

## Can you install a custom ROM on the Rabbit R1?

Yes. Rabbit lets you unlock the R1's bootloader, and once it's unlocked you can flash a system image of your own in place of rabbitOS. The R1 is a MediaTek Helio P35 (MT6765) device with Android underneath. Rabbit says unlocking voids the warranty, and flashing erases everything on the R1.

## What is r1os?

r1os is a custom operating system for the Rabbit R1, open source under the MIT licence. It replaces rabbitOS with r1os's own Android 15 image, built from AOSP, and an agent-first shell made for the R1's wheel, side button, mic, speaker and rotating camera.

- **Agents you talk to:** the real, unmodified Claude Code and Codex CLIs, sandboxed on the R1, on your own Claude or ChatGPT plan. No API keys.
- **Apps on request:** agents build small apps for the R1 in seconds, and use your Android apps for you.
- **Everyday tools:** alarms, timers, reminders, a recorder that transcribes, a translator, the camera, a journal, music and routines. Speech-to-text runs on the device.
- **A full Android device:** Android 15 apps from Aurora Store, with no Google account.
- **Dock mode:** the R1 on its side as a bedside clock with your widgets and agents.

See the [Introduction](/docs) for the whole picture.

## Is r1os a custom ROM?

Yes. In Android terms r1os is a custom ROM: its own system image, flashed over the stock one, with r1os as the home screen. It keeps Rabbit's kernel and vendor layer, because Rabbit's kernel is the only one with the scroll wheel's driver, so the wheel, button, camera motor and radios keep working.

## How do I install r1os on my Rabbit R1?

Unlock the bootloader, back up the R1's unique partitions, build the image, flash it from the bootloader, then deploy r1os's daemon and shell. [Install](/docs/start) walks through every step. Today you build the image from [source](https://github.com/M4cs/r1os) on Linux or WSL; the [companion](/docs/companion), a desktop app for Windows, is getting a wizard that installs r1os for you.

## Can I try r1os without flashing my R1?

Yes. [The simulator](/docs/develop#the-simulator) runs r1os's daemon and shell on your computer, with nothing to flash and no R1 needed.

## Can I go back to rabbitOS?

Yes. Rabbit's web flashing tool restores stock rabbitOS, and r1os has a command-line path that puts Rabbit's own system back. Both erase the R1. See [Back to stock rabbitOS](/docs/start#if-it-gets-stuck).

## Do I need an API key?

No. r1os drives the Claude Code and Codex CLIs under your own Claude or ChatGPT subscription, signed in on the R1. r1os never stores those credentials itself.

## Does r1os run Android apps?

Yes. Under r1os is a full Android 15 device. Aurora Store is built in for Google Play's catalog without a Google account. Apps that need Google Play Services may not work yet. See [Android apps](/docs/android).

## Is r1os made by Rabbit?

No. r1os is an independent project. It isn't made by, affiliated with or endorsed by Rabbit Inc., Anthropic, OpenAI or Google.

## Where do I get help?

Open an issue [on GitHub](https://github.com/M4cs/r1os/issues).
