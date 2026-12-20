#!/usr/bin/env bash
# Sourced by the lock holder. Only new batches have both markers.
managed_dir() {
    local dir=$1
    [[ "$dir" =~ ^/[a-zA-Z0-9_./-]+$ && -d "$dir" && ! -L "$dir" &&
       "$(readlink -f -- "$dir")" == "$dir" && -f "$dir/.managed-v1" && ! -L "$dir/.managed-v1" &&
       "$(cat -- "$dir/.managed-v1")" == "$dir" ]] || return 1
    awk -v p="$dir" '$5==p || index($5,p"/")==1 {exit 1}' /proc/self/mountinfo
}
release_intermediates() {
    local dir=$1 file
    managed_dir "$dir" && [[ "$dir" =~ /jobs/[0-9a-f]{12}\.[A-Za-z0-9]{6}$ ]] || return 1
    for file in source.tar source image control; do
        [[ ! -L "$dir/$file" ]] || return 1
    done
    for file in source.tar source image control; do
        rm -rf --one-file-system -- "$dir/$file" || return 1
    done
}
trim_batches() (
    local root=$1 kind=$2 dir status size stamp age now used=0
    [[ -d "$root" && "$(readlink -f -- "$root")" == "$root" ]] || exit 1
    now=$(date +%s)
    while read -r stamp dir; do
        [[ "$stamp" =~ ^[0-9]+$ && "$dir" != "${run_dir:-}" ]] || continue
        managed_dir "$dir" || continue
        age=$((now-stamp))
        (( age >= 0 )) || continue
        if [[ "$kind" == build ]]; then
            [[ "$dir" =~ /jobs/[0-9a-f]{12}\.[A-Za-z0-9]{6}$ ]] || continue
            status=$(cat "$dir/.finished" 2>/dev/null) || continue
            [[ "$status" == SUCCESS || "$status" == FAILED ]] || continue
            if [[ "$status" == FAILED && $age -lt 86400 ]]; then continue; fi
            release_intermediates "$dir" || { echo "清理跳过：$dir"; continue; }
        else
            [[ "$dir" =~ /releases/([0-9]{8}T[0-9]{6}\.[A-Za-z0-9]{6}|web-[a-f0-9]{32})$ ]] || continue
            grep -qxE 'status=(SUCCESS|FAILED|SKIPPED)' "$dir/status.env" || continue
            if grep -qx 'status=FAILED' "$dir/status.env" && ((age < 86400)); then continue; fi
        fi
        size=$(du -skx -- "$dir") || continue
        used=$((used+${size%%[[:space:]]*}))
        if ((age > 2592000 || used > 131072)); then
            managed_dir "$dir" && rm -rf --one-file-system -- "$dir" || echo "清理跳过：$dir"
        fi
    done < <(find "$root" -mindepth 2 -maxdepth 2 -name .finished -type f -printf '%T@ %h\n' |
             sort -nr | sed -E 's/^([0-9]+)\.[0-9]+ /\1 /')
)
register_candidate() (
    local dir=$1/managed-images
    [[ ! -L "$dir" ]] && mkdir -p -- "$dir" && [[ "$(readlink -f "$dir")" == "$dir" ]] || exit 1
    (set -C; printf '%s %s\n' "$image_id" "$revision" > "$dir/${release_image#*:}")
)
record_release() (
    local root=$1 dir=$1/managed-images file tag id rev users ref tmp
    [[ "$(readlink -f "$root")" == "$root" && -d "$root" ]] || exit 1
    tmp=$(mktemp "$root/rollback.XXXXXX") || exit 1
    printf '%s %s\n' "$image_id" "$old_image" > "$tmp" && mv -T -- "$tmp" "$root/rollback-pair" || exit 1
    [[ -d "$dir" && ! -L "$dir" && "$image_id" != "$old_image" &&
       "$(cat "$base/previous-image.txt")" == "$old_image" ]] || exit 1
    for file in "$dir"/*; do
        tag=${file##*/}
        [[ -f "$file" && ! -L "$file" && "$tag" =~ ^[0-9a-f]{12}-[0-9]{14}-[A-Za-z0-9]{6}$ ]] || continue
        read -r id rev < "$file" || continue
        [[ "$id" =~ ^sha256:[a-f0-9]{64}$ && "$rev" =~ ^[a-f0-9]{40}$ && "$tag" == "${rev:0:12}-"* &&
           "$id" != "$old_image" && "$id" != "$image_id" ]] || continue
        ref="dataagent/app:$tag"
        [[ "$(d image inspect --format '{{.Id}} {{index .Config.Labels "dataagent.application"}} {{index .Config.Labels "org.opencontainers.image.revision"}}' "$ref")" == "$id true $rev" ]] || continue
        users=$(d ps -aq --filter "ancestor=$id") || continue
        [[ -z "$users" ]] || continue
        d image rm "$ref" && rm -- "$file" || echo "镜像清理跳过：$ref"
    done
)
