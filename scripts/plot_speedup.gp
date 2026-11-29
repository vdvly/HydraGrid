# gnuplot script: speedup vs number of workers, dynamic vs static, from benchmark/results.csv.
# Usage: gnuplot -c plot_speedup.gp results.csv speedup.png
in  = ARG1
out = ARG2

set terminal pngcairo size 900,600 font "DejaVu Sans,12"
set output out
set datafile separator ","
set title "HydraGrid speedup: dynamic (pull) vs static (pre-split) load balancing"
set xlabel "Workers (heads)"
set ylabel "Speedup vs 1 worker"
set xrange [0.8:3.2]
set yrange [0:3.5]
set xtics 1
set grid
set key top left

# Column 1 = mode, 2 = workers, 3 = seconds, 4 = speedup. "every ::1" skips the header line.
plot x with lines dashtype 2 linecolor rgb "#888888" title "ideal (linear)", \
     in every ::1 using 2:(strcol(1) eq "dynamic" ? $4 : 1/0) with linespoints lw 3 pt 7 ps 1.5 lc rgb "#1f77b4" title "dynamic (pull)", \
     in every ::1 using 2:(strcol(1) eq "dynamic" ? $4 : 1/0):(sprintf("%.1fs", $3)) with labels offset 0,1.2 notitle, \
     in every ::1 using 2:(strcol(1) eq "static" ? $4 : 1/0) with linespoints lw 3 pt 5 ps 1.5 lc rgb "#d62728" title "static (pre-split)", \
     in every ::1 using 2:(strcol(1) eq "static" ? $4 : 1/0):(sprintf("%.1fs", $3)) with labels offset 0,-1.2 notitle
