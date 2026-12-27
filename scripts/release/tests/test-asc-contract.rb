# frozen_string_literal: true

# Gem-contract test for scripts/release/asc.rb: runs asc.rb's main() end to end through the REAL spaceship model layer
# (fastlane's Spaceship::ConnectAPI models) on top of a fake connection. Every Spaceship::ConnectAPI request method
# (get_/post_/patch_/delete_/add_...) is replaced by a checker that compares the keywords asc.rb's calls end up passing
# with the real method's parameter list (taken from the installed gem), then answers with canned JSON:API data. A call
# to a method that does not exist, with an unknown or missing keyword, or one without a canned answer, fails the test.
# Run by test-asc.sh (skipped there when spaceship cannot be loaded). Needs: ruby -e 'require "spaceship"'.
require 'json'
require 'stringio'
require 'tmpdir'
require 'fileutils'
require 'spaceship'
require_relative '../asc'

$failures = []
$calls = []
def check(cond, msg)
  $failures << msg unless cond
end

CA = Spaceship::ConnectAPI

def resp(data, included = [])
  CA::Response.new(body: { 'data' => data, 'included' => included })
end

def res(type, id, attrs = {}, rels = {})
  { 'type' => type, 'id' => id, 'attributes' => attrs, 'relationships' => rels }
end

APP = res('apps', '6774904527', 'bundleId' => 'org.andbible.ios')
BUILD_ATTRS = { 'version' => '2026.1205.71047', 'processingState' => 'VALID', 'expired' => false, 'uploadedDate' => '2026-12-05T07:10:47Z' }.freeze
STATE = { version: 'AppStoreVersion-state' }

# name => lambda(**kw) -> Response ; mutable scenario state in $sc
$sc = {}
CANNED = {
  get_apps: ->(**) { resp([$sc && $sc[:rights] ? res('apps', '6774904527', 'bundleId' => 'org.andbible.ios', 'contentRightsDeclaration' => $sc[:rights]) : APP]) },
  get_builds: ->(**) { resp([res('builds', 'b1', BUILD_ATTRS), res('builds', 'b0', BUILD_ATTRS.merge('version' => '2026.1128.210141', 'expired' => true))]) },
  get_beta_groups: ->(**) { resp([res('betaGroups', 'g1', 'name' => 'Public AndBible IOS Beta')]) },
  get_builds_for_beta_group: ->(**) { resp($sc[:in_group] ? [res('builds', 'b1', BUILD_ATTRS)] : []) },
  get_beta_build_localizations: ->(**) { resp($sc[:loc] ? [res('betaBuildLocalizations', 'l1', 'locale' => 'en-US', 'whatsNew' => '')] : []) },
  patch_beta_build_localizations: ->(**) { resp(res('betaBuildLocalizations', 'l1', 'locale' => 'en-US')) },
  post_beta_build_localizations: ->(**) { resp(res('betaBuildLocalizations', 'l2', 'locale' => 'en-US')) },
  add_beta_groups_to_build: ->(**) { resp([]) },
  post_beta_app_review_submissions: ->(**) { $sc[:sub_error] ? raise($sc[:sub_error]) : resp(res('betaAppReviewSubmissions', 's1')) },
  get_build_beta_details: ->(**) { $sc[:details_fail] ? raise('boom') : resp([res('buildBetaDetails', 'd1', 'externalBuildState' => $sc[:ext_state] || 'WAITING_FOR_BETA_REVIEW')]) },
  get_app_store_versions: ->(**) { resp($sc[:version] ? [res('appStoreVersions', 'v1', 'versionString' => '6.0.1300', 'appStoreState' => $sc[:version])] : []) },
  post_app_store_version: ->(**) { resp(res('appStoreVersions', 'v2', 'versionString' => '6.0.1300', 'appStoreState' => 'PREPARE_FOR_SUBMISSION')) },
  get_app_store_version_localizations: ->(**) { resp([res('appStoreVersionLocalizations', 'vl1', 'locale' => 'en-US')]) },
  patch_app_store_version_localization: ->(**) { resp(res('appStoreVersionLocalizations', 'vl1', 'locale' => 'en-US')) },
  post_app_store_version_localization: ->(**) { resp(res('appStoreVersionLocalizations', 'vl2', 'locale' => 'en-US')) },
  get_app_infos: ->(**) { resp([res('appInfos', 'ai1', 'state' => 'PREPARE_FOR_SUBMISSION')]) },
  get_app_info_localizations: ->(**) { resp([res('appInfoLocalizations', 'il1', 'locale' => 'en-US')]) },
  patch_app_info_localization: ->(**) { resp(res('appInfoLocalizations', 'il1', 'locale' => 'en-US')) },
  post_app_info_localization: ->(**) { resp(res('appInfoLocalizations', 'il2', 'locale' => 'en-US')) },
  get_app_screenshot_sets: lambda { |**|
    old = Array($sc[:old_shots]).each_with_index.map do |i, n|
      res('appScreenshots', i, 'sourceFileChecksum' => Array($sc[:old_md5])[n], 'assetDeliveryState' => { 'state' => $sc[:old_state] || 'COMPLETE' })
    end
    set = res('appScreenshotSets', 'ss0', { 'screenshotDisplayType' => 'APP_IPHONE_67' },
              'appScreenshots' => { 'data' => old.map { |o| { 'type' => 'appScreenshots', 'id' => o['id'] } } })
    resp($sc[:old_shots] ? [set] : [], old)
  },
  delete_app_screenshot: ->(**) { resp(nil) },
  post_app_screenshot_set: ->(**) { resp(res('appScreenshotSets', 'ss1', 'screenshotDisplayType' => 'APP_IPHONE_67')) },
  patch_app_store_version_with_build: ->(**) { resp(res('builds', 'b1', BUILD_ATTRS)) },
  patch_app_store_version: ->(**) { resp(res('appStoreVersions', 'v1', 'releaseType' => 'MANUAL')) },
  get_app_store_review_detail: ->(**) { resp($sc[:detail] ? res('appStoreReviewDetails', 'rd1', 'contactFirstName' => 'A') : nil).tap { |r| r.body['data'] = nil unless $sc[:detail] } },
  post_app_store_review_detail: ->(**) { resp(res('appStoreReviewDetails', 'rd2')) },
  patch_app_store_review_detail: ->(**) { resp(res('appStoreReviewDetails', 'rd1')) },
  patch_app: ->(**) { resp(APP) },
  get_review_submissions: ->(**) { resp($sc[:ready] ? [res('reviewSubmissions', 'rs1', 'state' => 'READY_FOR_REVIEW')] : []) },
  post_review_submission: ->(**) { resp(res('reviewSubmissions', 'rs2', 'state' => 'READY_FOR_REVIEW')) },
  post_review_submission_item: ->(**) { resp(res('reviewSubmissionItems', 'ri1')) },
  patch_review_submission: ->(**) { resp(res('reviewSubmissions', 'rs1', 'state' => 'WAITING_FOR_REVIEW')) },
  post_app_store_version_release_request: ->(**) { resp(res('appStoreVersionReleaseRequests', 'rr1')) }
}.freeze

# Strict kwarg check against the real signature, then the canned answer.
def strict(name, orig_params, kw)
  keys = orig_params.select { |t, _| %i[key keyreq].include?(t) }.map(&:last)
  req = orig_params.select { |t, _| t == :keyreq }.map(&:last)
  extra = kw.keys - keys
  missing = req - kw.keys
  check(extra.empty?, "#{name}: unknown keywords #{extra.inspect} (gem takes #{keys.inspect})")
  check(missing.empty?, "#{name}: missing required keywords #{missing.inspect}")
  $calls << [name, kw]
  canned = CANNED[name] or raise "no canned answer for #{name} (asc.rb made an unexpected request)"
  canned.call(**kw)
end

# The request methods live in the gem's API modules (Tunes::API, TestFlight::API, ...); ConnectAPI forwards to them.
API_MODULES = CA.constants.map { |c| CA.const_get(c) }.select { |m| m.is_a?(Module) && m.const_defined?(:API, false) }.map { |m| m.const_get(:API) }
REAL_PARAMS = {}
API_MODULES.each do |mod|
  mod.instance_methods(false).each { |m| REAL_PARAMS[m] = mod.instance_method(m).parameters if m =~ /\A(get|post|patch|delete|add|remove)_/ }
end
check(REAL_PARAMS.key?(:post_app_store_version), 'gem: post_app_store_version not found in the API modules')

class << CA
  REAL_PARAMS.each do |m, params|
    define_method(m) { |*args, **kw| args.empty? ? strict(m, params, kw) : raise("#{m}: positional args #{args.inspect}") }
  end
end

# Model-level helpers that would touch the network or the file uploader: keep the real signature check, skip the work.
module UploadGuard
  def upload_screenshot(client: nil, path: nil, wait_for_processing: true, position: nil)
    $calls << [:upload_screenshot, { path: path }]
    nil
  end
end
CA::AppScreenshotSet.prepend(UploadGuard)
%i[upload_screenshot].each do |m|
  check(CA::AppScreenshotSet.instance_method(m).parameters.map(&:last).include?(:path), "gem: #{m} lost :path")
end

def app_model
  CA::App.find('org.andbible.ios')
end

def run(argv)
  $calls.clear
  main(argv.dup, app: app_model)
end

def called(name) = $calls.select { |n, _| n == name }.map(&:last)

Dir.mktmpdir do |dir|
  notes = File.join(dir, 'notes.txt')
  File.write(notes, 'Test the new thing')
  meta = File.join(dir, 'meta')
  FileUtils.mkdir_p(File.join(meta, 'en-US'))
  { 'release_notes.txt' => 'new', 'description.txt' => 'd', 'name.txt' => 'AndBible', 'subtitle.txt' => 's' }.each { |f, c| File.write(File.join(meta, 'en-US', f), c) }
  shots = File.join(dir, 'shots', 'en-US', 'APP_IPHONE_67')
  FileUtils.mkdir_p(shots)
  File.write(File.join(shots, '1.png'), 'x')
  review = File.join(dir, 'review.yml')
  File.write(review, "contact_first_name: A\ncontact_last_name: B\ncontact_phone: '+358'\ncontact_email: a@b.c\ndemo_account_required: false\n")

  # builds: exact marketing version, newest first, ASC's stored number untouched
  $sc = {}
  r = run(%w[builds --version 6.0.1300])
  check(r[:builds].first == { number: '2026.1205.71047', state: 'VALID', expired: false }, "builds: #{r.inspect}")
  check(called(:get_builds).first[:filter]['preReleaseVersion.version'] == '6.0.1300', 'builds: exact version filter')

  # builds --group: membership of the beta group and externalBuildState for every VALID, non-expired build
  $sc = { in_group: true, ext_state: 'IN_BETA_TESTING' }
  r = run(['builds', '--version', '6.0.1300', '--group', 'Public AndBible IOS Beta'])
  check(r[:builds].first == { number: '2026.1205.71047', state: 'VALID', expired: false, in_group: true, external_state: 'IN_BETA_TESTING' }, "builds --group: #{r.inspect}")
  check(!r[:builds].last.key?(:in_group), "builds --group: expired build is not probed: #{r.inspect}")
  $sc = {}
  r = run(['builds', '--version', '6.0.1300', '--group', 'Public AndBible IOS Beta'])
  check(r[:builds].first[:in_group] == false, "builds --group: not in group: #{r.inspect}")

  # state
  $sc = { version: 'PENDING_DEVELOPER_RELEASE' }
  check(run(%w[state --version 6.0.1300]) == { state: 'PENDING_DEVELOPER_RELEASE' }, 'state')
  $sc = {}
  check(run(%w[state --version 6.0.1300]) == { state: nil }, 'state of a missing version is nil')

  # beta: existing localization patched, new one posted, review state from buildBetaDetail, failures reported
  beta = ['beta', '--version', '6.0.1300', '--build', '2026.1205.71047', '--group', 'Public AndBible IOS Beta', '--whats-new', notes]
  $sc = { loc: true }
  r = run(beta)
  check(r == { already: false, review: 'WAITING_FOR_BETA_REVIEW' }, "beta: #{r.inspect}")
  check(called(:patch_beta_build_localizations).first[:localization_id] == 'l1', 'beta: patch by localization_id')
  check(called(:add_beta_groups_to_build).first[:beta_group_ids] == ['g1'], 'beta: group added')
  $sc = {}
  run(beta)
  check(called(:post_beta_build_localizations).first[:attributes] == { locale: 'en-US', whatsNew: 'Test the new thing' }, 'beta: post localization attrs')
  $sc = { sub_error: 'something broke' }
  r = run(beta)
  check(r[:submission_error] == 'something broke', "beta: other submission error is reported: #{r.inspect}")
  $sc = { sub_error: 'STATE_ERROR: already submitted' }
  r = run(beta)
  check(!r.key?(:submission_error), 'beta: already-submitted error is tolerated')
  $sc = { details_fail: true }
  check(run(beta)[:review] == 'unknown', 'beta: unreadable review state is unknown, not a crash')
  $sc = { in_group: true }
  check(run(beta)[:already] == true, 'beta: already in group')
  check(called(:patch_beta_build_localizations).empty?, 'beta: nothing changed when already in group')
  check(called(:post_beta_app_review_submissions).empty?, 'beta: no review submission when already waiting for review')
  %w[WAITING_FOR_BETA_REVIEW IN_BETA_TESTING].each do |st|
    $sc = { in_group: true, ext_state: st }
    r = run(beta)
    check(r == { already: true, review: st } && called(:post_beta_app_review_submissions).empty?, "beta: #{st} in group is nothing to do: #{r.inspect}")
  end
  # Rerun after a failed review submission: in the group but still READY_FOR_BETA_SUBMISSION -> submit again.
  $sc = { in_group: true, ext_state: 'READY_FOR_BETA_SUBMISSION' }
  r = run(beta)
  check(called(:post_beta_app_review_submissions).size == 1, 'beta rerun: review submission retried')
  check(r[:already] == false && r[:review] == 'READY_FOR_BETA_SUBMISSION' && !r.key?(:submission_error), "beta rerun: #{r.inspect}")
  check(called(:patch_beta_build_localizations).empty? && called(:add_beta_groups_to_build).empty?, 'beta rerun: group and notes untouched')
  $sc = { in_group: true, ext_state: 'READY_FOR_BETA_SUBMISSION', sub_error: 'still broken' }
  check(run(beta)[:submission_error] == 'still broken', 'beta rerun: failing retry is reported')

  # production: new version, listing, screenshots, build, release type, review detail, submission
  prod = ['production', '--version', '6.0.1300', '--build', '2026.1205.71047', '--release-type', 'MANUAL', '--metadata', meta,
          '--screenshots', File.join(dir, 'shots'), '--review-info', review, '--encryption', 'false', '--third-party-content', 'false', '--idfa', 'false']
  $sc = {}
  check(run(prod) == { submitted: true }, 'production result')
  check(called(:post_app_store_version).size == 1, 'production: version created')
  check(called(:patch_app_store_version).first[:attributes] == { releaseType: 'MANUAL' }, 'production: release type')
  check(called(:post_app_store_review_detail).first[:attributes].keys.map(&:to_s).sort == %w[contactEmail contactFirstName contactLastName contactPhone demoAccountRequired].sort,
        "production: review detail keys #{called(:post_app_store_review_detail).first.inspect}")
  check(called(:patch_app_info_localization).size == 1, 'production: name/subtitle via app info localization')
  check(called(:upload_screenshot).size == 1, 'production: screenshot uploaded')
  check(called(:patch_review_submission).size == 1 && called(:post_review_submission).size == 1, 'production: submitted')
  $sc = { version: 'PREPARE_FOR_SUBMISSION', ready: true, detail: true }
  run(prod)
  check(called(:post_app_store_version).empty?, 'production rerun: version reused')
  check(called(:post_review_submission).empty?, 'production rerun: ready submission reused')
  check(called(:patch_app_store_review_detail).size == 1, 'production rerun: review detail updated')
  check(called(:patch_app).size == 1, 'production rerun: unanswered content rights declaration is set')
  # An answered declaration is kept: App Store Connect refuses the PATCH ("not acceptable for the current resource
  # state", 6.0.1294) and the earlier answer stands.
  $sc = { version: 'PREPARE_FOR_SUBMISSION', ready: true, detail: true, rights: 'USES_THIRD_PARTY_CONTENT' }
  check(run(prod) == { submitted: true }, 'production with answered content rights: submitted')
  check(called(:patch_app).empty?, 'production: answered content rights declaration is not patched')

  # screenshot folder names -> API display types; unknown folders fail before any write
valid = CA::AppScreenshotSet::DisplayType.constants.map { |c| CA::AppScreenshotSet::DisplayType.const_get(c) }
AscShots = Object.const_get(:SCREENSHOT_TYPES)
check(AscShots.values.all? { |v| valid.include?(v) }, "screenshot types not in the gem: #{AscShots.values - valid}")
check(AscShots == { 'iphone-6.9' => 'APP_IPHONE_67', 'iphone-6.5' => 'APP_IPHONE_65', 'ipad-13' => 'APP_IPAD_PRO_3GEN_129' }, 'screenshot mapping')
sh2 = File.join(dir, 'shots2', 'en-US')
%w[iphone-6.9 APP_IPHONE_65 ipad-13].each { |d| FileUtils.mkdir_p(File.join(sh2, d)); File.write(File.join(sh2, d, '1.png'), 'x') }
$sc = {}
run(prod.each_with_index.map { |a, i| prod[i - 1] == '--screenshots' ? File.join(dir, 'shots2') : a })
types = called(:post_app_screenshot_set).map { |k| k[:attributes][:screenshotDisplayType] }.sort
check(types == %w[APP_IPAD_PRO_3GEN_129 APP_IPHONE_65 APP_IPHONE_67], "screenshot sets created: #{types.inspect}")
bad = File.join(dir, 'shots3', 'en-US', 'iphone-9.9')
FileUtils.mkdir_p(bad); File.write(File.join(bad, '1.png'), 'x')
begin
  run(prod.each_with_index.map { |a, i| prod[i - 1] == '--screenshots' ? File.join(dir, 'shots3') : a })
  check(false, 'unknown screenshot folder accepted')
rescue SystemExit
  check($calls.none? { |n, _| n.to_s =~ /\A(post|patch|delete)_/ }, "unknown folder: writes happened before validation: #{$calls.map(&:first)}")
end

# new screenshots are uploaded before the old ones are deleted (a failed upload must not leave an empty set)
$sc = { old_shots: %w[o1 o2] }
run(prod)
order = $calls.map(&:first).select { |n| %i[upload_screenshot delete_app_screenshot].include?(n) }
check(order == %i[upload_screenshot delete_app_screenshot delete_app_screenshot], "screenshots: upload before delete: #{order.inspect}")
# a set that would exceed Apple's 10 per set with old and new together is cleared first
$sc = { old_shots: (1..10).map { |i| "o#{i}" } }
run(prod)
order = $calls.map(&:first).select { |n| %i[upload_screenshot delete_app_screenshot].include?(n) }
check(order.first == :delete_app_screenshot && order.last == :upload_screenshot, "screenshots: full set cleared first: #{order.inspect}")
# a set that already holds exactly the local files, in the same order and processed, is left alone
order_of = -> { $calls.map(&:first).select { |n| %i[upload_screenshot delete_app_screenshot post_app_screenshot_set].include?(n) } }
two = File.join(dir, 'shots-two')
FileUtils.mkdir_p(File.join(two, 'en-US', 'APP_IPHONE_67'))
%w[a b].each_with_index { |c, i| File.write(File.join(two, 'en-US', 'APP_IPHONE_67', "#{i + 1}.png"), c) }
with_two = prod.each_with_index.map { |a, i| prod[i - 1] == '--screenshots' ? two : a }
md5 = %w[a b].map { |c| Digest::MD5.hexdigest(c) }
$sc = { old_shots: %w[o1 o2], old_md5: md5 }
check(run(with_two) == { submitted: true }, 'unchanged screenshots: still submitted')
check(order_of.call.empty?, "unchanged screenshots touched: #{order_of.call.inspect}")
run(with_two + ['--force-screenshots'])
check(order_of.call.count(:upload_screenshot) == 2 && order_of.call.count(:delete_app_screenshot) == 2, "--force-screenshots: #{order_of.call.inspect}")
{ 'reordered' => { old_shots: %w[o1 o2], old_md5: md5.reverse }, 'one changed' => { old_shots: %w[o1 o2], old_md5: [md5[0], 'x'] },
  'one missing' => { old_shots: %w[o1], old_md5: md5[0, 1] }, 'extra one' => { old_shots: %w[o1 o2 o3], old_md5: md5 + ['x'] },
  'no checksum' => { old_shots: %w[o1 o2] }, 'failed processing' => { old_shots: %w[o1 o2], old_md5: md5, old_state: 'FAILED' } }.each do |name, sc|
  $sc = sc
  run(with_two)
  check(order_of.call.count(:upload_screenshot) == 2 && order_of.call.count(:delete_app_screenshot) == sc[:old_shots].size, "screenshots #{name}: #{order_of.call.inspect}")
end
# a screenshot locale without a metadata folder is logged, not silently skipped
$sc = {}
extra = File.join(dir, 'shots4')
FileUtils.mkdir_p(File.join(extra, 'en-US', 'APP_IPHONE_67')); File.write(File.join(extra, 'en-US', 'APP_IPHONE_67', '1.png'), 'x')
FileUtils.mkdir_p(File.join(extra, 'fi', 'APP_IPHONE_67')); File.write(File.join(extra, 'fi', 'APP_IPHONE_67', '1.png'), 'x')
err = StringIO.new
$stderr = err
run(prod.each_with_index.map { |a, i| prod[i - 1] == '--screenshots' ? extra : a })
$stderr = STDERR
check(err.string.include?('fi') && err.string =~ /no metadata/, "screenshots: locale without metadata folder is logged: #{err.string.inspect}")

# release
  $sc = { version: 'PENDING_DEVELOPER_RELEASE' }
  check(run(%w[release --version 6.0.1300]) == { released: true }, 'release')
  check(called(:post_app_store_version_release_request).first[:app_store_version_id] == 'v1', 'release request on the version')
end

if $failures.empty?
  puts 'asc gem contract: ok'
else
  warn $failures.map { |f| "  - #{f}" }.join("\n")
  exit 1
end
