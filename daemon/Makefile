# Host build to try the daemon without a device (never touches /data or /dev/socket):
#   make test-build && ./run-host-test.sh
CFLAGS ?= -Wall -Wextra -Werror -O1 -g
T = /var/tmp-disk/pcroot-host
test-build:
	mkdir -p $(T)
	$(CC) $(CFLAGS) -DPC_ROOT_STATE_DIR='"$(T)/state"' -DPC_ROOT_SOCKET='"$(T)/sock"' -DPC_ROOT_SHELL='"/bin/sh"' -DPC_ROOT_SU_DIR='""' -o $(T)/pc-rootd src/pc-rootd.c -lutil
	$(CC) $(CFLAGS) -DPC_ROOT_STATE_DIR='"$(T)/state"' -DPC_ROOT_SOCKET='"$(T)/sock"' -o $(T)/su src/su.c
