# Run before uv or Python. No worker bytes cross SSH until both pipes and exit status are checked.
use strict;
use warnings;
use IO::Select;
use POSIX qw(setsid);
use Time::HiRes qw(alarm sleep);

my $runtime = "VG-PROBE 1 RUNTIME_UNAVAILABLE\n";
my $update = "VG-PROBE 1 CLIENT_UNAVAILABLE\n";
my $valid = qr/\AVG-PROBE 1 (?:READY|LOCKED|LOGIN_WINDOW|CLIENT_UNAVAILABLE|RUNTIME_UNAVAILABLE|PERMISSION_UNAVAILABLE)\n\z/;
my ($pid, $status);
my $frame = "";
my $ok = eval {
    local $SIG{ALRM} = local $SIG{TERM} = local $SIG{HUP} = local $SIG{INT} = sub { die "stop" };
    # Reserve time for process-group cleanup within four seconds.
    alarm 3.75;
    my $read = sysread(STDIN, my $extra, 1);
    exit 2 if !defined($read) || $read;
    pipe(my $out, my $outWrite) or die;
    pipe(my $err, my $errWrite) or die;
    $pid = fork();
    die unless defined $pid;
    if (!$pid) {
        setsid() >= 0 or POSIX::_exit(1);
        open(STDOUT, ">&", $outWrite) or POSIX::_exit(1);
        open(STDERR, ">&", $errWrite) or POSIX::_exit(1);
        exec { $ARGV[0] } @ARGV or POSIX::_exit(1);
    }
    close $outWrite;
    close $errWrite;
    my $pipes = IO::Select->new($out, $err);
    while ($pipes->count) {
        for my $pipe ($pipes->can_read) {
            my $limit = $pipe == $err ? 4096 : 129 - length($frame);
            my $n = sysread($pipe, my $bytes, $limit);
            die unless defined $n;
            if (!$n) {
                die if $pipe == $out && length($frame) && $frame !~ $valid;
                $pipes->remove($pipe);
                next;
            }
            # Diagnostics cannot change a valid frame or mask EX_DATAERR.
            next if $pipe == $err;
            $frame .= $bytes;
            die if length($frame) > 128 || ($frame =~ /\n/ && $frame !~ $valid);
        }
    }
    waitpid($pid, 0) == $pid or die;
    $status = $?;
    1;
};
alarm 0;
if ($pid && (!$ok || kill(0, -$pid))) {
    # Even after a successful waitpid, a descendant can keep the worker group alive.
    # Give the worker's TERM handler time to remove its private socket directory.
    kill 'TERM', -$pid;
    sleep 0.1;
    kill 'KILL', -$pid;
    if (!$ok) {
        kill 'KILL', $pid;
        $status = $? if waitpid($pid, 0) == $pid;
    }
}
# A nonempty invalid response takes precedence over any worker failure.
my $invalid = $frame !~ $valid && (length($frame) || ($ok && !$status));
if ($invalid || (defined($status) && $status == (65 << 8))) {
    print $update;
    exit 65;
}
print ($ok && !$status ? $frame : $runtime);
