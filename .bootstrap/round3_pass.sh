#!/bin/bash
case "$1" in
  *Username*) echo quant-maker ;;
  *Password*) cat "$HOME/.qingyu_gh_token" ;;
esac
